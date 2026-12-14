package com.example.mhtmllens

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.mhtmllens.mhtml.MhtmlParser
import com.example.mhtmllens.model.ArchiveAccess
import com.example.mhtmllens.model.ArchiveFormat
import com.example.mhtmllens.model.ArchiveItem
import com.example.mhtmllens.scanner.ArchiveScanner
import com.example.mhtmllens.scanner.ScanFolder
import com.example.mhtmllens.scanner.ScanRules
import com.example.mhtmllens.scanner.ScanScope
import com.example.mhtmllens.storage.ArchiveIndexSnapshot
import com.example.mhtmllens.storage.ArchiveIndexStore
import com.example.mhtmllens.storage.ScanFolderStore
import com.example.mhtmllens.storage.StorageLocations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LoadedArchive(val item: ArchiveItem, val archive: MhtmlParser.Archive)

data class AppUiState(
    val archives: List<ArchiveItem> = emptyList(),
    val openedFiles: List<ArchiveItem> = emptyList(),
    val rules: ScanRules = ScanRules(),
    val ready: Boolean = false,
    val canReadStorage: Boolean = false,
    val canReadDownloads: Boolean = false,
    val scope: ScanScope = ScanScope.DOWNLOADS,
    val pending: ScanScope? = null,
    val activeFolder: ScanFolder? = null,
    val downloadsExcluded: Boolean = false,
    val filesChecked: Int = 0,
    val scanProgress: ArchiveScanner.Progress? = null,
    val loadingId: String? = null,
    val selected: LoadedArchive? = null,
    val error: String? = null
) {
    val isScanning: Boolean get() = pending != null
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val scanner = ArchiveScanner(application)
    private val store = ArchiveIndexStore(application)
    private val wideStore = ArchiveIndexStore(application, wide = true)
    private val folderStore = ScanFolderStore(application)
    private val locations = StorageLocations(application)
    private var snapshot = ArchiveIndexSnapshot()
    private val indexReady = CompletableDeferred<Unit>()
    private val writes = Channel<ArchiveIndexSnapshot>(Channel.CONFLATED)
    private val wideWrites = Channel<ArchiveIndexSnapshot>(Channel.CONFLATED)
    private var scanJob: Job? = null
    private var openJob: Job? = null
    private var initialUriConsumed = false
    private var autoScanAttempted = false

    private val _ui = MutableStateFlow(AppUiState())
    val ui: StateFlow<AppUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            snapshot = withContext(Dispatchers.IO) { store.load() }
            val rules = runCatching {
                withContext(Dispatchers.IO) { folderStore.load(snapshot.treeFiles.keys, locations) }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                indexReady.complete(Unit)
                _ui.update { it.copy(error = "读取扫描规则失败，已暂停扫描") }
                return@launch
            }
            val direct = downloadsOnly(rules)
            _ui.update {
                it.copy(
                    archives = direct,
                    openedFiles = manualFiles(),
                    rules = rules,
                    ready = true,
                    filesChecked = if (snapshot.lastDownloadsScanMillis > 0L) snapshot.filesChecked else 0
                )
            }
            indexReady.complete(Unit)
            scanIfReady()
        }
        viewModelScope.launch(Dispatchers.IO) {
            for (value in writes) runCatching { store.save(value) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            for (value in wideWrites) runCatching { wideStore.save(value) }
        }
    }

    private fun manualFiles() = snapshot.archives.filter {
        it.access == ArchiveAccess.CONTENT && !DocumentsContract.isTreeUri(it.uri)
    }

    private fun downloadsOnly(rules: ScanRules): List<ArchiveItem> {
        if (rules.blocks(locations.downloads.absolutePath)) return emptyList()
        // Legacy cache may also contain nested Downloads and previously granted trees.
        return snapshot.archives.filter { item ->
            when (item.access) {
                ArchiveAccess.FILE -> item.file.parentFile == locations.downloads
                ArchiveAccess.CONTENT -> snapshot.lastDownloadsScanMillis > 0 &&
                    DocumentsContract.isTreeUri(item.uri)
            }
        }
    }

    private fun refreshAccess() {
        val canRead = scanner.canReadStorage()
        // A saved path alone is not a permission. A provider can revoke the tree
        // while the app is away; keep cached rows but offer access recovery.
        val savedDownloads = _ui.value.rules.included.filter { it.localPath == locations.downloads.absolutePath }
        val grants = if (canRead || savedDownloads.isEmpty()) emptySet() else {
            runCatching {
                getApplication<Application>().contentResolver.persistedUriPermissions
                    .filter { it.isReadPermission }.map { it.uri.toString() }.toSet()
            }.getOrDefault(emptySet())
        }
        _ui.update { current ->
            current.copy(
                canReadStorage = canRead,
                downloadsExcluded = current.rules.blocks(locations.downloads.absolutePath),
                canReadDownloads = canRead || savedDownloads.any { it.uri in grants }
            )
        }
    }

    fun scanIfReady() {
        if (!_ui.value.ready) return
        refreshAccess()
        // Nothing on resume or cold launch may trigger recursive device discovery.
        if (!autoScanAttempted && _ui.value.canReadDownloads &&
            snapshot.lastDownloadsScanMillis == 0L && !_ui.value.isScanning
        ) {
            autoScanAttempted = true
            scan(ScanScope.DOWNLOADS)
        }
    }

    fun scan(scope: ScanScope, selected: ScanFolder? = null) {
        if (!_ui.value.ready || _ui.value.isScanning) return
        val rules = _ui.value.rules
        _ui.update { it.copy(pending = scope, error = null, scanProgress = null) }
        scanJob = viewModelScope.launch {
            try {
                val direct = scope == ScanScope.DOWNLOADS
                val previous = if (direct) snapshot else withContext(Dispatchers.IO) { wideStore.load() }
                val scan = scanner.scan(scope, rules, selected, previous) { progress ->
                    _ui.update { it.copy(scanProgress = progress) }
                }
                ensureActive()
                scan.downloads?.let { downloads ->
                    // Keep Back and the next cold launch in sync with an authoritative
                    // full scan. Also retain direct opens that raced discovery.
                    snapshot = downloads.copy(
                        archives = (downloads.archives + manualFiles()).distinctBy { it.id },
                        lastDownloadsScanMillis = System.currentTimeMillis()
                    )
                    persistSnapshot()
                }
                if (!direct) {
                    wideWrites.trySend(ArchiveIndexSnapshot(scan.items, scan.fingerprints))
                }
                _ui.update {
                    it.copy(
                        archives = scan.items,
                        scope = scope,
                        activeFolder = selected,
                        filesChecked = scan.filesChecked,
                        error = if (scan.skipped > 0) "已跳过 ${scan.skipped} 个无法读取的位置或文件，请检查授权" else null
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.userMessage()) }
            } finally {
                _ui.update { it.copy(pending = null, scanProgress = null) }
            }
        }
    }

    fun showDownloads() {
        if (_ui.value.isScanning) return
        _ui.update {
            it.copy(
                scope = ScanScope.DOWNLOADS,
                activeFolder = null,
                archives = downloadsOnly(it.rules),
                filesChecked = if (snapshot.lastDownloadsScanMillis > 0L) snapshot.filesChecked else 0
            )
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
    }

    fun addFolder(uri: Uri, exclude: Boolean) {
        viewModelScope.launch {
            indexReady.await()
            if (!_ui.value.ready || _ui.value.isScanning) return@launch
            val folder = try {
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                    StorageLocations(getApplication<Application>()).describe(uri)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _ui.update { it.copy(error = "无法保留文件夹授权，请重新选择") }
                return@launch
            }
            if (_ui.value.isScanning) return@launch
            changeFolder(folder, exclude, remove = false)
            if (!exclude) {
                if (folder.localPath == locations.downloads.absolutePath) scan(ScanScope.DOWNLOADS)
                else scan(ScanScope.FOLDERS, folder)
            }
        }
    }

    fun excludeLocalFolder(folder: ScanFolder) = changeFolder(folder, exclude = true, remove = false)

    fun removeFolder(folder: ScanFolder, exclude: Boolean) = changeFolder(folder, exclude, remove = true)

    private fun changeFolder(folder: ScanFolder, exclude: Boolean, remove: Boolean) {
        val current = _ui.value
        if (!current.ready || current.isScanning) return
        val next = if (remove) current.rules.remove(folder, exclude) else current.rules.add(folder, exclude)
        folderStore.save(next)
        if (remove && (next.excluded + next.included).none { it.uri == folder.uri }) {
            val uri = Uri.parse(folder.uri)
            if (uri.scheme == "content") runCatching {
                getApplication<Application>().contentResolver.releasePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        // Do not retain stale rows from an excluded/revoked tree. Never initiate a
        // second device-wide read just because a user edited a setting.
        val reset = (exclude && !remove) || (!exclude && remove)
        _ui.update {
            if (reset) it.copy(
                rules = next,
                scope = ScanScope.DOWNLOADS,
                activeFolder = null,
                archives = downloadsOnly(next),
                filesChecked = 0,
                error = if (exclude) "已排除此文件夹及子文件夹，不会删除原文件" else "已移除扫描位置"
            ) else it.copy(rules = next)
        }
        refreshAccess()
    }

    fun openInitialUri(uri: Uri) {
        // A retained ViewModel already handled ACTION_VIEW before the configuration change.
        if (initialUriConsumed) return
        initialUriConsumed = true
        addAndOpen(uri)
    }

    fun addAndOpen(uri: Uri) {
        takeReadPermission(uri)
        openJob?.cancel()
        openJob = viewModelScope.launch {
            indexReady.await()
            _ui.update { it.copy(error = null, loadingId = uri.toString()) }
            val item = try {
                scanner.inspectUri(uri)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ensureActive()
                _ui.update { it.copy(loadingId = null, error = "无法读取文件，请检查授权或重新选择。") }
                return@launch
            }
            ensureActive()
            if (item == null) {
                _ui.update {
                    it.copy(
                        loadingId = null,
                        error = "这个文件不像 MHTML / MHT / HTML / HTM 文档。"
                    )
                }
                return@launch
            }

            val merged = (listOf(item) + snapshot.archives.filterNot { it.id == item.id })
                .sortedByDescending { it.modifiedMillis }
            snapshot = snapshot.copy(archives = merged)
            persistSnapshot()
            _ui.update { it.copy(openedFiles = manualFiles()) }
            openItem(item)
        }
    }

    fun open(item: ArchiveItem) {
        openJob?.cancel()
        openJob = viewModelScope.launch { openItem(item) }
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.openItem(item: ArchiveItem) {
        _ui.update { it.copy(loadingId = item.id, error = null) }
        val valid = runCatching { scanner.verify(item) }
        ensureActive()
        valid.onFailure { if (it is CancellationException) throw it }
        if (valid.getOrNull() == false) {
            val remaining = snapshot.archives.filterNot { it.id == item.id }
            snapshot = snapshot.copy(archives = remaining)
            persistSnapshot()
            _ui.update {
                it.copy(
                    archives = it.archives.filterNot { row -> row.id == item.id },
                    openedFiles = manualFiles(),
                    loadingId = null,
                    error = "此文件不再符合网页存档格式，已移出书库。"
                )
            }
            return
        }
        val parsed = runCatching {
            valid.getOrThrow()
            withContext(Dispatchers.IO) {
                val bytes = scanner.readArchiveBytes(item) { ensureActive() }
                ensureActive()
                when (item.format) {
                    ArchiveFormat.MHTML -> MhtmlParser.parse(bytes)
                    ArchiveFormat.HTML -> MhtmlParser.parseHtml(
                        bytes = bytes,
                        fallbackTitle = item.displayName
                    )
                }
            }
        }

        ensureActive()
        parsed.onSuccess { archive ->
            val selectedItem = item.copy(
                title = archive.title.ifBlank { item.title },
                sourceUrl = archive.rootUrl ?: item.sourceUrl
            )
            fun refresh(rows: List<ArchiveItem>) = rows.map { if (it.id == item.id) selectedItem else it }
            snapshot = snapshot.copy(archives = refresh(snapshot.archives))
            persistSnapshot()
            _ui.update {
                it.copy(
                    loadingId = null,
                    selected = LoadedArchive(selectedItem, archive),
                    archives = refresh(it.archives),
                    openedFiles = manualFiles()
                )
            }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            _ui.update { it.copy(loadingId = null, error = "打开失败：${e.userMessage()}") }
        }
    }

    fun closeArchive() {
        openJob?.cancel()
        _ui.update { it.copy(selected = null, loadingId = null) }
    }

    fun clearError() {
        _ui.update { it.copy(error = null) }
    }

    private fun persistSnapshot() {
        writes.trySend(snapshot)
    }

    private fun takeReadPermission(uri: Uri) {
        runCatching {
            getApplication<Application>().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    private fun Throwable.userMessage(): String =
        localizedMessage?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
}
