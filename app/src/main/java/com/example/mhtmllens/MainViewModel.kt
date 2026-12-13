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
    val folders: List<ScanFolder> = emptyList(),
    val trail: List<ScanFolder> = emptyList(),
    val openedFiles: List<ArchiveItem> = emptyList(),
    val rules: ScanRules = ScanRules(),
    val ready: Boolean = false,
    val canReadStorage: Boolean = false,
    val canReadDownloads: Boolean = false,
    val downloadsExcluded: Boolean = false,
    val showingAll: Boolean = false,
    val requestId: Long = 0,
    val isScanning: Boolean = false,
    val listingIssue: String? = null,
    val scanProgress: ArchiveScanner.Progress? = null,
    val filesChecked: Int = 0,
    val loadingId: String? = null,
    val selected: LoadedArchive? = null,
    val error: String? = null
) {
    val canGoUp: Boolean get() = showingAll || trail.isNotEmpty()
    val location: String get() = if (showingAll) "all" else trail.lastOrNull()?.uri ?: "downloads"
    val scope: ScanScope get() = when {
        showingAll -> ScanScope.ALL
        trail.isNotEmpty() -> ScanScope.FOLDERS
        else -> ScanScope.DOWNLOADS
    }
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
    private data class Page(val files: List<ArchiveItem>, val children: List<ScanFolder>, val checked: Int)
    private val pages = LinkedHashMap<String, Page>()
    private var access: Set<String>? = null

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
            _ui.update { it.copy(ready = true, rules = rules, openedFiles = manualFiles()) }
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

    // Do not trust a persisted location after a user revokes its tree permission.
    // Changing permissions invalidates saved visual rows, not the offline index.
    private fun refreshAccess(): Boolean {
        val current = _ui.value
        val storage = scanner.canReadStorage()
        val available = if (current.rules.included.isEmpty()) emptySet() else scanner.grantedTrees()
        val grants = current.rules.included.filter { it.grantUri?.let(available::contains) == true }
        val keys = grants.mapNotNull { it.grantUri }.toSet()
        val changed = access != keys || current.canReadStorage != storage
        access = keys
        _ui.update {
            it.copy(
                canReadStorage = storage,
                canReadDownloads = storage || grants.any { root -> root.localPath == locations.downloads.absolutePath },
                downloadsExcluded = it.rules.blocks(locations.downloads.absolutePath)
            )
        }
        if (changed) pages.clear()
        return changed
    }

    fun scanIfReady() {
        if (!_ui.value.ready) return
        val changed = refreshAccess()
        val current = _ui.value
        if (changed) {
            browse(readableTrail(current.trail))
        } else if (!current.showingAll && !current.isScanning && current.selected == null) {
            browse(current.trail)
        }
    }

    private fun readableTrail(trail: List<ScanFolder>): List<ScanFolder> {
        val state = _ui.value
        return trail.takeWhile { folder ->
            val grant = folder.grantUri
            val readable = if (grant == null) state.canReadStorage
                else grant in access.orEmpty()
            readable && !state.rules.blocks(folder)
        }
    }

    fun goUp() {
        val current = _ui.value
        if (current.showingAll) browse(current.trail)
        else if (current.trail.isNotEmpty()) browse(current.trail.dropLast(1))
    }

    fun enter(folder: ScanFolder) {
        if (_ui.value.folders.any { it.uri == folder.uri }) browse(_ui.value.trail + folder)
    }

    fun openLocation(folder: ScanFolder) {
        if (folder.grantUri?.let(access.orEmpty()::contains) != true) {
            _ui.update { it.copy(error = "文件夹授权已失效，请重新添加") }
        } else if (_ui.value.rules.blocks(folder)) {
            _ui.update { it.copy(error = "此位置已排除，请先取消排除") }
        } else {
            browse(if (folder.localPath == locations.downloads.absolutePath) emptyList() else listOf(folder))
        }
    }

    fun refresh() = browse(_ui.value.trail)
    fun scanAll() = browse(_ui.value.trail, all = true)

    private fun browse(trail: List<ScanFolder>, all: Boolean = false) {
        val current = _ui.value
        if (!current.ready) return
        val target = trail.lastOrNull()
        val key = target?.uri ?: "downloads"
        val direct = target == null && current.canReadDownloads && !current.downloadsExcluded
        val scope = when {
            all -> ScanScope.ALL
            direct -> ScanScope.DOWNLOADS
            else -> ScanScope.FOLDERS
        }
        val cached = when {
            all -> null
            key in pages -> pages[key]
            direct -> Page(downloadsOnly(current.rules), emptyList(), snapshot.fingerprints.size)
            else -> null
        }

        // Folders are actionable while type detection is still running. A cancelled
        // directory must never publish late folder/progress callbacks into its child.
        val request = current.requestId + 1
        scanJob?.cancel()
        if (current.loadingId != null && current.selected == null &&
            (trail != current.trail || all != current.showingAll)
        ) openJob?.cancel()
        _ui.update {
            it.copy(
                requestId = request, trail = trail, showingAll = all,
                folders = cached?.children.orEmpty(), archives = cached?.files.orEmpty(),
                filesChecked = cached?.checked ?: 0, isScanning = true, scanProgress = null, listingIssue = null,
                loadingId = if (trail == current.trail && all == current.showingAll) it.loadingId else null
            )
        }
        fun publish(change: (AppUiState) -> AppUiState) {
            _ui.update { if (it.requestId == request) change(it) else it }
        }
        scanJob = viewModelScope.launch {
            try {
                val previous = when (scope) {
                    ScanScope.DOWNLOADS -> snapshot
                    ScanScope.FOLDERS -> ArchiveIndexSnapshot()
                    ScanScope.ALL -> withContext(Dispatchers.IO) { wideStore.load() }
                }
                val rules = if (!direct && !all && target == null) {
                    current.rules.copy(included = current.rules.included.filter { it.grantUri?.let(access.orEmpty()::contains) == true })
                } else current.rules
                val scan = scanner.scan(
                    scope, rules, if (all) null else target, previous,
                    onFolders = { rows -> if (!all) publish { it.copy(folders = rows) } }
                ) { progress -> publish { it.copy(scanProgress = progress) } }
                ensureActive()
                if (_ui.value.requestId != request) return@launch
                if (scope == ScanScope.DOWNLOADS) {
                    snapshot = ArchiveIndexSnapshot(
                        archives = (scan.items + manualFiles()).distinctBy { it.id },
                        fingerprints = scan.fingerprints,
                        lastDownloadsScanMillis = System.currentTimeMillis()
                    )
                    persistSnapshot()
                }
                if (all) {
                    wideWrites.trySend(ArchiveIndexSnapshot(scan.items, scan.fingerprints))
                } else {
                    pages.remove(key)
                    if (scan.items.size + scan.folders.size <= 2_048) {
                        pages[key] = Page(scan.items, scan.folders, scan.filesChecked)
                    }
                    if (pages.size > 8) pages.remove(pages.keys.first())
                }
                publish {
                    it.copy(
                        archives = scan.items, folders = if (all) emptyList() else scan.folders,
                        filesChecked = scan.filesChecked,
                        error = if (scan.skipped > 0) "已跳过 ${scan.skipped} 个无法读取的位置或文件，请检查授权" else it.error
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (all) {
                    publish { it.copy(error = "扫描失败：${e.userMessage()}") }
                    browse(trail)
                } else {
                    publish { it.copy(listingIssue = "暂时无法读取此目录，请检查授权或重试。") }
                }
            } finally {
                publish { it.copy(isScanning = false, scanProgress = null) }
            }
        }
    }

    fun cancelScan() {
        val current = _ui.value
        if (current.showingAll) {
            browse(current.trail)
        } else {
            scanJob?.cancel()
            _ui.update {
                it.copy(
                    requestId = it.requestId + 1, isScanning = false, scanProgress = null,
                    listingIssue = "已取消，当前列表可能不完整。"
                )
            }
        }
    }

    fun addFolder(uri: Uri, exclude: Boolean) {
        viewModelScope.launch {
            indexReady.await()
            if (!_ui.value.ready) return@launch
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
            changeFolder(folder, exclude, remove = false)
        }
    }

    fun exclude(folder: ScanFolder) = changeFolder(folder, exclude = true, remove = false)
    fun removeFolder(folder: ScanFolder, exclude: Boolean) = changeFolder(folder, exclude, remove = true)

    private fun changeFolder(folder: ScanFolder, exclude: Boolean, remove: Boolean) {
        val current = _ui.value
        if (!current.ready) return
        val next = if (remove) current.rules.remove(folder, exclude) else current.rules.add(folder, exclude)
        folderStore.save(next)
        val grant = folder.grantUri
        if (remove && grant != null && !next.referencesGrant(grant)) {
            runCatching {
                getApplication<Application>().contentResolver.releasePersistableUriPermission(
                    Uri.parse(grant), Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        pages.clear()
        _ui.update { it.copy(rules = next) }
        refreshAccess()
        // A settings edit never triggers a recursive device scan.
        if (!exclude && !remove && !next.blocks(folder)) openLocation(folder)
        else browse(readableTrail(current.trail))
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
