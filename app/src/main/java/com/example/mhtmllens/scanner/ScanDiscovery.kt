package com.example.mhtmllens.scanner

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.example.mhtmllens.model.ArchiveAccess
import com.example.mhtmllens.storage.FileFingerprint
import com.example.mhtmllens.storage.StorageLocations
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

internal data class Candidate(
    val stamp: FileFingerprint,
    val access: ArchiveAccess,
    val locator: String,
    val inDownloads: Boolean
) {
    val itemId: String get() = if (access == ArchiveAccess.FILE) "file:" + locator else stamp.path
}

/** One queue across all locations, so overlapping trees are inspected once,
 * and the determinate progress denominator never changes between roots. */
internal class ScanDiscovery(
    context: Context,
    private val locations: StorageLocations,
    private val rules: ScanRules,
    private val checkActive: () -> Unit
) {
    private val resolver = context.contentResolver
    private val queue = linkedMapOf<String, Candidate>()
    val candidates: Collection<Candidate> get() = queue.values
    private val excludedDocuments = rules.excluded.mapNotNull { folder ->
        val uri = Uri.parse(folder.uri)
        if (!DocumentsContract.isTreeUri(uri)) null
        else Triple(uri, DocumentsContract.getTreeDocumentId(uri), folder.localPath)
    }
    var skipped = 0
        private set
    private var readable = 0
    // Only a successful listing of the directory itself (even when empty)
    // allows a wide scan to replace the shallow startup index.
    var listedDownloads = false
        private set

    fun collect(scope: ScanScope, canReadStorage: Boolean, selected: ScanFolder?) {
        val trees = selected?.let(::listOf) ?: rules.included
        if (scope == ScanScope.DOWNLOADS) {
            if (canReadStorage) {
                raw(locations.downloads, recursive = false)
            } else {
                val downloads = rules.included.firstOrNull { it.localPath == locations.downloads.absolutePath }
                    ?: throw IOException("请先授权 Downloads 或选择可读取的文件夹")
                tree(downloads, recursive = false)
            }
            return
        }
        if (scope == ScanScope.ALL && canReadStorage) {
            locations.volumes.values.distinct().forEach { root -> source { raw(root, recursive = true) } }
        }
        for (folder in trees) {
            checkActive()
            source { tree(folder, recursive = true) }
        }
        if (readable == 0) throw IOException("无法访问扫描位置，请重新授权文件夹")
    }

    private fun source(block: () -> Unit) {
        val before = queue.size
        try {
            block()
            readable++
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Don't publish a partial snapshot of a failed root. Other grants
            // remain usable even if one provider is unmounted or revoked.
            if (queue.size > before) {
                val keys = queue.keys.drop(before)
                for (key in keys) queue.remove(key)
            }
            skipped++
        }
    }

    private fun raw(root: File, recursive: Boolean) {
        var listed = false
        var incomplete = false
        discoverLocalFiles(
            root, recursive, rules, checkActive,
            onSkipped = { file ->
                skipped++
                if (file.parentFile == locations.downloads) incomplete = true
            },
            onListed = { if (it == locations.downloads) listed = true }
        ) { file, attrs ->
            val path = file.absolutePath
            val stamp = FileFingerprint(path, attrs.size(), attrs.lastModifiedTime().toMillis(), file.name)
            queue[path] = Candidate(stamp, ArchiveAccess.FILE, path, file.parentFile == locations.downloads)
        }
        if (listed && !incomplete) listedDownloads = true
    }

    private fun tree(folder: ScanFolder, recursive: Boolean) {
        val tree = Uri.parse(folder.uri)
        val authority = tree.authority ?: throw IOException("文件夹授权失效")
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val exclusions = excludedDocuments.filter { it.first.authority == authority }
        if (folder.localPath?.let(rules::blocks) == true) return
        val rootDoc = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        if (exclusions.any { (uri, id, path) ->
            isBlockedRoot(rootId, folder.localPath, id, path) {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && DocumentsContract.isChildDocument(
                    resolver, DocumentsContract.buildDocumentUriUsingTree(uri, id), rootDoc
                )
            }
        }) return
        val pending = ArrayDeque<Pair<String, String?>>()
        pending.add(rootId to folder.localPath)
        val visited = mutableSetOf<String>()
        var listed = false
        while (pending.isNotEmpty()) {
            checkActive()
            val (id, parent) = pending.removeLast()
            if (!visited.add(id) || exclusions.any { it.second == id } ||
                parent?.let(rules::blocks) == true) continue
            val inDownloads = parent == locations.downloads.absolutePath
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val cursor = resolver.query(children, COLUMNS, null, null, null)
                ?: throw IOException("无法读取文件夹")
            cursor.use {
                val idColumn = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
                val mimeColumn = it.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
                val nameColumn = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
                val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
                val modifiedColumn = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
                while (it.moveToNext()) {
                    checkActive()
                    val child = it.getString(idColumn) ?: continue
                    val name = it.getString(nameColumn) ?: "Offline document"
                    val path = locations.localPath(authority, child)
                        ?: parent?.let { p -> File(p, name).absolutePath }
                    if (it.getString(mimeColumn) == Document.MIME_TYPE_DIR) {
                        if (recursive) pending.add(child to path)
                        continue
                    }
                    if (path?.let(rules::blocks) == true) continue
                    // Tree anchors differ for overlapping SAF grants; provider +
                    // document ID identify the same object across both anchors.
                    val identity = path ?: "doc:" + authority + "/" + child
                    if (identity in queue) continue
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, child).toString()
                    val stamp = FileFingerprint(
                        "content:" + uri,
                        if (sizeColumn >= 0 && !it.isNull(sizeColumn)) it.getLong(sizeColumn) else -1L,
                        if (modifiedColumn >= 0 && !it.isNull(modifiedColumn)) it.getLong(modifiedColumn) else 0L,
                        name
                    )
                    queue[identity] = Candidate(stamp, ArchiveAccess.CONTENT, uri, inDownloads)
                }
                if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) {
                    throw IOException("文件夹尚未加载完成")
                }
            }
            if (inDownloads) listed = true
        }
        if (listed) listedDownloads = true
    }

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED
        )
    }
}
