package com.example.mhtmllens

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.mhtmllens.mhtml.MhtmlParser
import com.example.mhtmllens.model.ArchiveAccess
import com.example.mhtmllens.model.ArchiveFormat
import com.example.mhtmllens.model.ArchiveItem
import com.example.mhtmllens.scanner.ArchiveScanner
import com.example.mhtmllens.storage.ArchiveIndexSnapshot
import com.example.mhtmllens.storage.ArchiveIndexStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LoadedArchive(val item: ArchiveItem, val archive: MhtmlParser.Archive)

data class AppUiState(
    val archives: List<ArchiveItem> = emptyList(),
    val isScanning: Boolean = false,
    val filesChecked: Int = 0,
    val scanProgress: ArchiveScanner.Progress? = null,
    val permissionRequired: Boolean = false,
    val loadingId: String? = null,
    val selected: LoadedArchive? = null,
    val error: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val scanner = ArchiveScanner(application)
    private val store = ArchiveIndexStore(application)
    private var snapshot = ArchiveIndexSnapshot()
    private val indexReady = CompletableDeferred<Unit>()
    private val writes = Channel<ArchiveIndexSnapshot>(Channel.CONFLATED)

    private val _ui = MutableStateFlow(AppUiState())
    val ui: StateFlow<AppUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            snapshot = withContext(Dispatchers.IO) { store.load() }
            _ui.update { it.copy(archives = snapshot.archives, filesChecked = snapshot.fingerprints.size) }
            indexReady.complete(Unit)
            scanIfReady()
        }
        viewModelScope.launch(Dispatchers.IO) {
            for (value in writes) runCatching { store.save(value) }
        }
    }

    fun scanDownloads() {
        if (_ui.value.isScanning) return
        _ui.update { it.copy(isScanning = true, error = null, filesChecked = 0, scanProgress = null) }
        viewModelScope.launch {
            indexReady.await()
            val result = runCatching { scanner.scanDownloads(snapshot, ::showScanProgress) }
            result.onSuccess { scan ->
                val updatedArchives = if (scan.permissionRequired) snapshot.archives else {
                    // Preserve URIs the user opened while the filesystem pass was running.
                    (scan.items.filter { it.access == ArchiveAccess.FILE } +
                        snapshot.archives.filter { it.access == ArchiveAccess.CONTENT })
                        .distinctBy { it.id }.sortedByDescending { it.modifiedMillis }
                }
                if (!scan.permissionRequired) {
                    snapshot = snapshot.copy(
                        archives = updatedArchives,
                        fingerprints = scan.fingerprints,
                        lastDownloadsScanMillis = System.currentTimeMillis()
                    )
                    persistSnapshot()
                }
                _ui.update {
                    it.copy(
                        archives = updatedArchives,
                        isScanning = false,
                        scanProgress = null,
                        filesChecked = scan.filesChecked,
                        permissionRequired = scan.permissionRequired
                    )
                }
            }.onFailure { endFailedScan(it) }
        }
    }

    fun scanTree(uri: Uri) {
        if (_ui.value.isScanning) return
        takeReadPermission(uri)
        _ui.update { it.copy(isScanning = true, error = null, permissionRequired = false, filesChecked = 0, scanProgress = null) }
        viewModelScope.launch {
            indexReady.await()
            runCatching { scanner.scanTree(uri, snapshot, ::showScanProgress) }
                .onSuccess { scan ->
                    val tree = uri.toString()
                    val replaced = snapshot.treeFiles[tree].orEmpty() + scan.treeFiles
                    val merged = (scan.items + snapshot.archives.filterNot { it.id in replaced })
                        .distinctBy { it.id }
                        .sortedByDescending { it.modifiedMillis }
                    snapshot = snapshot.copy(
                        archives = merged,
                        fingerprints = scan.fingerprints,
                        treeFiles = snapshot.treeFiles + (tree to scan.treeFiles)
                    )
                    persistSnapshot()
                    _ui.update {
                        it.copy(
                            archives = merged,
                            isScanning = false,
                            scanProgress = null,
                            filesChecked = scan.filesChecked
                        )
                    }
                }
                .onFailure { endFailedScan(it) }
        }
    }

    fun addAndOpen(uri: Uri) {
        takeReadPermission(uri)
        viewModelScope.launch {
            indexReady.await()
            _ui.update { it.copy(error = null, loadingId = uri.toString()) }
            val item = runCatching { scanner.inspectUri(uri) }
                .onFailure { if (it is CancellationException) throw it }.getOrNull()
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
            _ui.update { it.copy(archives = merged) }
            open(item)
        }
    }

    fun open(item: ArchiveItem) {
        viewModelScope.launch {
            _ui.update { it.copy(loadingId = item.id, error = null) }
            val valid = runCatching { scanner.verify(item) }
            valid.onFailure { if (it is CancellationException) throw it }
            if (valid.getOrNull() == false) {
                val remaining = snapshot.archives.filterNot { it.id == item.id }
                snapshot = snapshot.copy(archives = remaining)
                persistSnapshot()
                _ui.update {
                    it.copy(archives = remaining, loadingId = null, error = "此文件不再符合网页存档格式，已移出书库。")
                }
                return@launch
            }
            val parsed = runCatching {
                valid.getOrThrow()
                withContext(Dispatchers.IO) {
                    val bytes = scanner.readArchiveBytes(item)
                    when (item.format) {
                        ArchiveFormat.MHTML -> MhtmlParser.parse(bytes)
                        ArchiveFormat.HTML -> MhtmlParser.parseHtml(
                            bytes = bytes,
                            fallbackTitle = item.displayName
                        )
                    }
                }
            }

            parsed.onSuccess { archive ->
                val updated = snapshot.archives.map { old ->
                    if (old.id == item.id && archive.title.isNotBlank()) {
                        old.copy(
                            title = archive.title,
                            sourceUrl = archive.rootUrl ?: old.sourceUrl
                        )
                    } else old
                }
                snapshot = snapshot.copy(archives = updated)
                persistSnapshot()
                val selectedItem = updated.firstOrNull { it.id == item.id } ?: item
                _ui.update {
                    it.copy(
                        loadingId = null,
                        selected = LoadedArchive(selectedItem, archive),
                        archives = updated
                    )
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                _ui.update { it.copy(loadingId = null, error = "打开失败：${e.userMessage()}") }
            }
        }
    }

    fun closeArchive() {
        _ui.update { it.copy(selected = null) }
    }

    fun clearError() {
        _ui.update { it.copy(error = null) }
    }

    fun scanIfReady() {
        val canAutoScan = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()

        // Auto-scan only once on a fresh install/index. Existing cached results are
        // shown immediately on later launches; the user can manually request an
        // incremental refresh without rereading unchanged files.
        if (
            indexReady.isCompleted && canAutoScan &&
            snapshot.lastDownloadsScanMillis == 0L &&
            !_ui.value.isScanning
        ) {
            scanDownloads()
        }
    }

    private fun persistSnapshot() {
        writes.trySend(snapshot)
    }

    private fun showScanProgress(progress: ArchiveScanner.Progress) {
        _ui.update { it.copy(filesChecked = progress.checked, scanProgress = progress) }
    }

    private fun endFailedScan(error: Throwable) {
        if (error is CancellationException) throw error
        _ui.update { it.copy(isScanning = false, scanProgress = null, error = error.userMessage()) }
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
