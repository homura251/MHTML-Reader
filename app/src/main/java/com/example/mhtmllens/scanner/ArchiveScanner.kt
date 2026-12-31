package com.example.mhtmllens.scanner

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import com.example.mhtmllens.mhtml.ArchiveSignature
import com.example.mhtmllens.mhtml.MhtmlParser
import com.example.mhtmllens.model.ArchiveAccess
import com.example.mhtmllens.model.ArchiveFormat
import com.example.mhtmllens.model.ArchiveItem
import com.example.mhtmllens.storage.ArchiveIndexSnapshot
import com.example.mhtmllens.storage.FileFingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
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
        val permissionRequired: Boolean = false,
        val treeFiles: Set<String> = emptySet()
    )

    data class Progress(val checked: Int, val total: Int) {
        val fraction: Float?
            get() = if (total > 0) checked.coerceIn(0, total).toFloat() / total else null

        val isFinishing: Boolean
            get() = checked >= total
    }

    suspend fun scanDownloads(
        previous: ArchiveIndexSnapshot = ArchiveIndexSnapshot(),
        onProgress: (Progress) -> Unit = {}
    ): ScanResult = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            return@withContext ScanResult(
                items = previous.archives,
                filesChecked = 0,
                fingerprints = previous.fingerprints,
                permissionRequired = true
            )
        }

        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!downloads.exists() || !downloads.canRead()) {
            return@withContext ScanResult(previous.archives, 0, previous.fingerprints)
        }
        // Discover files once. Reuse this queue to inspect content, not a second directory walk.
        val candidates = downloads.walkTopDown()
            .maxDepth(MAX_DEPTH)
            .onEnter { dir -> ensureActive(); !dir.name.startsWith('.') }
            .filter { ensureActive(); it.isFile }
            .toList()
        val pass = ScanPass(previous, candidates.size, onProgress)
        // Keep SAF fingerprints; this scan owns only absolute filesystem paths.
        val fingerprints = previous.fingerprints.filterKeys { it.startsWith(CONTENT_PREFIX) }.toMutableMap()
        candidates.forEach { file ->
            ensureActive()
            val path = file.absolutePath
            val stamp = FileFingerprint(path, file.length(), file.lastModified(), file.name)
            pass.check(
                stamp = stamp,
                itemId = "file:$path",
                name = file.name,
                access = ArchiveAccess.FILE,
                locator = path,
                fingerprints = fingerprints,
                open = { FileInputStream(file) }
            )
        }

        ScanResult(
            items = (pass.found + previous.archives.filter { it.access == ArchiveAccess.CONTENT })
                .distinctBy { it.id }.sortedByDescending { it.modifiedMillis },
            filesChecked = pass.checked,
            fingerprints = fingerprints
        )
    }

    suspend fun scanTree(
        treeUri: Uri,
        previous: ArchiveIndexSnapshot = ArchiveIndexSnapshot(),
        onProgress: (Progress) -> Unit = {}
    ): ScanResult = withContext(Dispatchers.IO) {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val candidates = mutableListOf<TreeCandidate>()
        val files = mutableSetOf<String>()
        val visitedDirectories = mutableSetOf<String>()
        val staleTreeFiles = previous.treeFiles[treeUri.toString()].orEmpty()
        val fingerprints = previous.fingerprints.filterKeys { it !in staleTreeFiles }.toMutableMap()

        fun visit(documentId: String, depth: Int) {
            ensureActive()
            if (depth >= MAX_DEPTH || !visitedDirectories.add(documentId)) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
            // Get metadata once per directory instead of per-row DocumentFile binder calls.
            val folders = mutableListOf<String>()
            val cursor = resolver.query(children, CHILD_COLUMNS, null, null, null)
                ?: throw IOException("无法读取文件夹")
            cursor.use {
                val idColumn = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
                val mimeColumn = it.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
                val nameColumn = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
                val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
                val modifiedColumn = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
                while (it.moveToNext()) {
                    ensureActive()
                    val childId = it.getString(idColumn) ?: continue
                    val name = it.getString(nameColumn) ?: "Offline document"
                    if (it.getString(mimeColumn) == Document.MIME_TYPE_DIR) {
                        folders += childId
                    } else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val key = "$CONTENT_PREFIX$uri"
                        if (!files.add(key)) continue
                        val stamp = FileFingerprint(
                            key,
                            if (sizeColumn >= 0 && !it.isNull(sizeColumn)) it.getLong(sizeColumn) else -1L,
                            if (modifiedColumn >= 0 && !it.isNull(modifiedColumn)) it.getLong(modifiedColumn) else 0L,
                            name
                        )
                        candidates += TreeCandidate(uri, stamp)
                    }
                }
            }
            folders.forEach { visit(it, depth + 1) }
        }

        visit(rootId, 0)
        val pass = ScanPass(previous, candidates.size, onProgress)
        // Enumerate once, and open streams only after the provider cursors are closed.
        candidates.forEach { (uri, stamp) ->
            ensureActive()
            pass.check(
                stamp = stamp,
                itemId = stamp.path,
                name = stamp.displayName,
                access = ArchiveAccess.CONTENT,
                locator = uri.toString(),
                fingerprints = fingerprints,
                open = { resolver.openInputStream(uri) ?: throw IOException("无法读取文件") }
            )
        }
        ScanResult(pass.found.sortedByDescending { it.modifiedMillis }, pass.checked, fingerprints, treeFiles = files)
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

    suspend fun readDocument(item: ArchiveItem): MhtmlParser.Document? = withContext(Dispatchers.IO) {
        readDocument(item) {
            when (item.access) {
                ArchiveAccess.FILE -> FileInputStream(item.file)
                ArchiveAccess.CONTENT -> resolver.openInputStream(item.uri) ?: throw IOException("无法读取文件")
            }
        }
    }

    private data class TreeCandidate(val uri: Uri, val stamp: FileFingerprint)

    private inner class ScanPass(
        previous: ArchiveIndexSnapshot,
        private val total: Int,
        private val onProgress: (Progress) -> Unit
    ) {
        private val reportEvery = maxOf(1, total / 100)

        init {
            onProgress(Progress(0, total))
        }
        private val oldItems = previous.archives.associateBy { it.id }
        private val oldFingerprints = previous.fingerprints
        val found = mutableListOf<ArchiveItem>()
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
                    fingerprints[stamp.path] = stamp
                    old?.let(found::add)
                    return
                }
                try {
                    inspect(name, locator, access, itemId, stamp.sizeBytes, stamp.modifiedMillis, open)?.let(found::add)
                    if (comparable) fingerprints[stamp.path] = stamp
                } catch (_: IOException) {
                    // Retry on next scan; a transient read failure is not a non-web file.
                    fingerprints.remove(stamp.path)
                } catch (_: SecurityException) {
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
        if (size in 0L..5L) return null
        val prefix = open().use { ArchiveSignature.readCandidate(it) } ?: return null
        val format = detectFormat(prefix, name, size) ?: return null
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

    private fun snapshotLocation(prefix: ByteArray): String? {
        val text = prefix.toString(Charsets.ISO_8859_1)
            .substringBefore("\r\n\r\n").substringBefore("\n\n")
            .replace(Regex("\\r?\\n[ \\t]+"), " ")
        return Regex("(?im)^Snapshot-Content-Location:[ \\t]*(.+)$")
            .find(text)?.groupValues?.getOrNull(1)?.trim()
    }

    companion object {
        internal fun readDocument(item: ArchiveItem, open: () -> InputStream): MhtmlParser.Document? {
            val prefix = open().use { ArchiveSignature.readCandidate(it) } ?: return null
            if (detectFormat(prefix, item.displayName, item.sizeBytes) != item.format) return null
            return when (item.format) {
                ArchiveFormat.HTML -> MhtmlParser.HtmlDocument(prefix, item.displayName, open)
                ArchiveFormat.MHTML -> MhtmlParser.parse(readArchiveBytes(open()))
            }
        }

        internal fun detectFormat(prefix: ByteArray, name: String, size: Long): ArchiveFormat? =
            when (ArchiveSignature.detect(prefix, allowHtmlFragment = hasKnownExtension(name, ArchiveFormat.HTML))) {
                ArchiveSignature.Format.MHTML -> ArchiveFormat.MHTML.takeIf { size <= MAX_ARCHIVE_BYTES }
                ArchiveSignature.Format.HTML -> ArchiveFormat.HTML
                null -> null
            }

        private fun hasKnownExtension(name: String, format: ArchiveFormat): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            return when (format) {
                ArchiveFormat.MHTML -> lower.endsWith(".mhtml") || lower.endsWith(".mht")
                ArchiveFormat.HTML -> lower.endsWith(".html") || lower.endsWith(".htm")
            }
        }

        private fun readArchiveBytes(input: InputStream): ByteArray {
            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_ARCHIVE_BYTES) {
                        throw IllegalArgumentException("文件超过 ${MAX_ARCHIVE_BYTES / 1024 / 1024} MB 安全上限")
                    }
                    out.write(buffer, 0, read)
                }
                return out.toByteArray()
            }
        }

        private const val CONTENT_PREFIX = "content:"
        private const val MAX_DEPTH = 16
        private val CHILD_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED
        )
        const val MAX_ARCHIVE_BYTES = 256L * 1024L * 1024L
    }
}
