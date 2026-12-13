package com.example.mhtmllens.scanner

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import com.example.mhtmllens.mhtml.ArchiveSignature
import com.example.mhtmllens.mhtml.MhtmlParser
import com.example.mhtmllens.model.ArchiveAccess
import com.example.mhtmllens.model.ArchiveFormat
import com.example.mhtmllens.model.ArchiveItem
import com.example.mhtmllens.storage.ArchiveIndexSnapshot
import com.example.mhtmllens.storage.FileFingerprint
import com.example.mhtmllens.storage.StorageLocations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

class ArchiveScanner(private val context: Context) {
    private val resolver get() = context.contentResolver

    data class ScanResult(
        val items: List<ArchiveItem>,
        val filesChecked: Int,
        val fingerprints: Map<String, FileFingerprint> = emptyMap(),
        val skipped: Int = 0,
        val folders: List<ScanFolder> = emptyList()
    )

    data class Progress(val checked: Int, val total: Int) {
        val fraction: Float?
            get() = if (total > 0) checked.coerceIn(0, total).toFloat() / total else null

        val isFinishing: Boolean
            get() = checked >= total
    }

    fun canReadStorage(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

    /** A remembered URI alone is not evidence that the grant still exists. */
    fun hasReadGrant(folder: ScanFolder): Boolean {
        val grant = folder.grantUri ?: return folder.uri.startsWith("file:") && canReadStorage()
        return try {
            resolver.persistedUriPermissions.any { it.isReadPermission && it.uri.toString() == grant }
        } catch (_: SecurityException) {
            false
        }
    }

    private val recentFolders = FolderCache()

    /** DOWNLOADS and FOLDERS are directory listings, not recursive scans. onFolders
     * runs on the IO dispatcher before opening any file, including on a cache miss. */
    suspend fun scan(
        scope: ScanScope,
        rules: ScanRules,
        selected: ScanFolder?,
        previous: ArchiveIndexSnapshot,
        onFolders: (List<ScanFolder>) -> Unit = {},
        onProgress: (Progress) -> Unit
    ): ScanResult = withContext(Dispatchers.IO) {
        val key = selected?.uri?.takeIf { scope == ScanScope.FOLDERS }
        val cached = key?.let(recentFolders::get) ?: previous
        val result = suspendCancellableCoroutine<ScanResult> { task ->
            val signal = CancellationSignal()
            task.invokeOnCancellation { signal.cancel() }
            task.resumeWith(runCatching {
                inspectDirectory(scope, rules, selected, cached, onFolders, onProgress, signal) {
                    ensureActive()
                }
            })
        }
        ensureActive()
        if (key != null && result.skipped == 0) {
            recentFolders.put(key, ArchiveIndexSnapshot(result.items, result.fingerprints))
        }
        result
    }

    private fun inspectDirectory(
        scope: ScanScope,
        rules: ScanRules,
        selected: ScanFolder?,
        previous: ArchiveIndexSnapshot,
        onFolders: (List<ScanFolder>) -> Unit,
        onProgress: (Progress) -> Unit,
        signal: CancellationSignal,
        checkActive: () -> Unit
    ): ScanResult {
        val discovery = ScanDiscovery(context, StorageLocations(context), rules, signal, checkActive)
        discovery.collect(scope, canReadStorage(), selected)
        checkActive()
        val folders = discovery.folders
        if (scope != ScanScope.ALL) onFolders(folders)
        val pass = ScanPass(
            previous, discovery.candidates.size, onProgress,
            if (scope == ScanScope.DOWNLOADS) Int.MAX_VALUE else MAX_WIDE_NEGATIVE_STAMPS
        )
        val fingerprints = linkedMapOf<String, FileFingerprint>()
        for (candidate in discovery.candidates) {
            checkActive()
            val (stamp, access, locator) = candidate
            pass.check(
                stamp = stamp,
                itemId = candidate.itemId,
                name = stamp.displayName,
                access = access,
                locator = locator,
                fingerprints = fingerprints,
                open = {
                    when (access) {
                        ArchiveAccess.FILE -> FileInputStream(locator)
                        ArchiveAccess.CONTENT -> {
                            val asset = resolver.openAssetFileDescriptor(Uri.parse(locator), "r", signal)
                                ?: throw IOException("无法读取文件")
                            try {
                                asset.createInputStream() // Closing the stream closes its descriptor.
                            } catch (e: Exception) {
                                asset.close()
                                throw e
                            }
                        }
                    }
                }
            )
        }
        // Never replace a good index with an apparent empty scan when access disappeared.
        if (pass.checked > 0 && pass.failed == pass.checked) throw IOException("文件无法读取，请检查授权")
        checkActive()
        return ScanResult(
            folders = folders,
            items = pass.found.sortedByDescending { it.modifiedMillis },
            filesChecked = pass.checked,
            fingerprints = fingerprints,
            skipped = discovery.skipped + pass.failed
        )
    }

    suspend fun inspectUri(uri: Uri): ArchiveItem? = withContext(Dispatchers.IO) {
        val doc = DocumentFile.fromSingleUri(context, uri)
        inspect(
            name = doc?.name ?: "Offline document",
            locator = uri.toString(),
            access = ArchiveAccess.CONTENT,
            id = "$CONTENT_PREFIX$uri",
            size = doc?.length()?.takeIf { it > 0L } ?: -1L,
            modified = doc?.lastModified()?.takeIf { it > 0L } ?: System.currentTimeMillis(),
            open = { resolver.openInputStream(uri) ?: throw IOException("无法读取文件") }
        )
    }

    suspend fun verify(item: ArchiveItem): Boolean = withContext(Dispatchers.IO) {
        val input = open(item) ?: throw IOException("无法读取文件")
        input.use { stream ->
            val prefix = ArchiveSignature.readCandidate(stream) ?: return@use false
            detectFormat(prefix, item.displayName) == item.format
        }
    }

    private fun open(item: ArchiveItem): InputStream? = when (item.access) {
        ArchiveAccess.FILE -> FileInputStream(item.file)
        ArchiveAccess.CONTENT -> resolver.openInputStream(item.uri)
    }

    fun readArchiveBytes(item: ArchiveItem, checkActive: () -> Unit = {}): ByteArray {
        checkActive()
        val input = open(item) ?: error("无法读取文件")
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                checkActive()
                val read = stream.read(buffer)
                if (read <= 0) break
                total += read
                if (total > MAX_ARCHIVE_BYTES) {
                    throw IllegalArgumentException("文件超过 ${MAX_ARCHIVE_BYTES / 1024 / 1024} MB 安全上限")
                }
                out.write(buffer, 0, read)
            }
            checkActive()
            return out.toByteArray()
        }
    }

    private inner class ScanPass(
        previous: ArchiveIndexSnapshot,
        private val total: Int,
        private val onProgress: (Progress) -> Unit,
        private val maxMisses: Int
    ) {
        private var misses = 0
        private val reportEvery = maxOf(1, total / 100)

        init {
            onProgress(Progress(0, total))
        }
        private val oldItems = previous.archives.associateBy { it.id }
        private val oldFingerprints = previous.fingerprints
        val found = mutableListOf<ArchiveItem>()
        var failed = 0
            private set
        var checked = 0
            private set

        fun check(
            stamp: FileFingerprint,
            itemId: String,
            name: String,
            access: ArchiveAccess,
            locator: String,
            fingerprints: MutableMap<String, FileFingerprint>,
            open: () -> InputStream
        ) {
            try {
                val old = oldItems[itemId]
                // Unknown provider metadata and failed opens must never create stale negative cache entries.
                val comparable = stamp.sizeBytes >= 0L && stamp.modifiedMillis > 0L
                if (comparable && oldFingerprints[stamp.path] == stamp && (old == null || old.displayName == name)) {
                    if (old != null || misses++ < maxMisses) fingerprints[stamp.path] = stamp
                    old?.let(found::add)
                    return
                }
                try {
                    val item = inspect(name, locator, access, itemId, stamp.sizeBytes, stamp.modifiedMillis, open)
                    item?.let(found::add)
                    if (comparable && (item != null || misses++ < maxMisses)) fingerprints[stamp.path] = stamp
                } catch (_: IOException) {
                    // Retry on next scan; a transient read failure is not a non-web file.
                    failed++
                    fingerprints.remove(stamp.path)
                } catch (_: SecurityException) {
                    failed++
                    fingerprints.remove(stamp.path)
                }
            } finally {
                checked++
                if (checked == 1 || checked == total || checked % reportEvery == 0) {
                    onProgress(Progress(checked, total))
                }
            }
        }
    }

    private fun inspect(
        name: String,
        locator: String,
        access: ArchiveAccess,
        id: String,
        size: Long,
        modified: Long,
        open: () -> InputStream
    ): ArchiveItem? {
        if (size in 0L..5L || size > MAX_ARCHIVE_BYTES) return null
        val prefix = open().use { ArchiveSignature.readCandidate(it) } ?: return null
        val format = detectFormat(prefix, name) ?: return null
        val title = when (format) {
            ArchiveFormat.MHTML -> MhtmlParser.previewTitle(prefix)
            ArchiveFormat.HTML -> MhtmlParser.previewHtmlTitle(prefix, allowHtmlFragment = hasKnownExtension(name, format))
        }.orEmpty().ifBlank { name }

        return ArchiveItem(
            id = id,
            displayName = name,
            locator = locator,
            access = access,
            format = format,
            sizeBytes = size.coerceAtLeast(0L),
            modifiedMillis = modified,
            title = title,
            sourceUrl = if (format == ArchiveFormat.MHTML) snapshotLocation(prefix) else null,
            hasExtension = hasKnownExtension(name, format)
        )
    }

    private fun detectFormat(prefix: ByteArray, name: String): ArchiveFormat? =
        when (ArchiveSignature.detect(prefix, allowHtmlFragment = hasKnownExtension(name, ArchiveFormat.HTML))) {
            ArchiveSignature.Format.MHTML -> ArchiveFormat.MHTML
            ArchiveSignature.Format.HTML -> ArchiveFormat.HTML
            null -> null
        }

    private fun snapshotLocation(prefix: ByteArray): String? {
        val text = prefix.toString(Charsets.ISO_8859_1)
            .substringBefore("\r\n\r\n").substringBefore("\n\n")
            .replace(Regex("\\r?\\n[ \\t]+"), " ")
        return Regex("(?im)^Snapshot-Content-Location:[ \\t]*(.+)$")
            .find(text)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun hasKnownExtension(name: String, format: ArchiveFormat): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return when (format) {
            ArchiveFormat.MHTML -> lower.endsWith(".mhtml") || lower.endsWith(".mht")
            ArchiveFormat.HTML -> lower.endsWith(".html") || lower.endsWith(".htm")
        }
    }

    companion object {
        // Avoid building an unbounded JSON tree for every non-page on a large device.
        // This caps only cached misses; discovery, progress and hits are never truncated.
        private const val MAX_WIDE_NEGATIVE_STAMPS = 12_000
        private const val CONTENT_PREFIX = "content:"
        const val MAX_ARCHIVE_BYTES = 256L * 1024L * 1024L
    }
}
