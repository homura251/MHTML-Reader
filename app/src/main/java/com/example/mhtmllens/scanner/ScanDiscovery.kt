package com.example.mhtmllens.scanner

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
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
    val locator: String
) {
    val itemId: String get() = if (access == ArchiveAccess.FILE) "file:" + locator else stamp.path
}

/** One queue across all locations, so overlapping trees are inspected once,
 * and the determinate progress denominator never changes between roots. */
internal class ScanDiscovery(
    context: Context,
    private val locations: StorageLocations,
    private val rules: ScanRules,
    private val signal: CancellationSignal,
    private val checkActive: () -> Unit
) {
    private val resolver = context.contentResolver
    private val queue = linkedMapOf<String, Candidate>()
    val candidates: Collection<Candidate> get() = queue.values
    private val directories = linkedMapOf<String, ScanFolder>()
    val folders: List<ScanFolder>
        get() = directories.values.sortedWith(compareBy<ScanFolder> { it.label.lowercase() }.thenBy { it.uri })

    private val excludedDocuments = rules.excluded.mapNotNull { folder ->
        val uri = Uri.parse(folder.uri)
        if (!DocumentsContract.isTreeUri(uri)) null
        else Triple(uri, targetId(uri), folder.localPath)
    }
    var skipped = 0
        private set
    private var readable = 0

    fun collect(scope: ScanScope, canReadStorage: Boolean, selected: ScanFolder?) {
        when (scope) {
            ScanScope.DOWNLOADS -> {
                if (canReadStorage) {
                    raw(locations.downloads, recursive = false)
                } else {
                    val downloads = rules.included.firstOrNull {
                        it.localPath == locations.downloads.absolutePath
                    } ?: throw IOException("请授权 Downloads 或打开已选择的文件夹")
                    tree(downloads, recursive = false)
                }
            }
            ScanScope.FOLDERS -> {
                if (selected != null) {
                    readFolder(selected, canReadStorage, recursive = false)
                } else {
                    // The locations page is navigation, not a request to read every grant.
                    for (folder in rules.included) {
                        checkActive()
                        if (!rules.blocks(folder)) directories[folder.uri] = folder
                    }
                }
            }
            ScanScope.ALL -> {
                if (canReadStorage) {
                    locations.volumes.values.distinct().forEach { root ->
                        source { raw(root, recursive = true) }
                    }
                }
                for (folder in rules.included) {
                    checkActive()
                    source { readFolder(folder, canReadStorage, recursive = true) }
                }
                if (readable == 0) throw IOException("无法访问扫描位置，请重新授权文件夹")
            }
        }
    }

    private fun readFolder(folder: ScanFolder, canReadStorage: Boolean, recursive: Boolean) {
        if (rules.blocks(folder)) return
        val uri = Uri.parse(folder.uri)
        when {
            DocumentsContract.isTreeUri(uri) -> tree(folder, recursive)
            uri.scheme == "file" && canReadStorage -> {
                val file = File(uri.path ?: throw IOException("文件夹路径不存在")).normalize()
                if (locations.volumes.values.none { file.absolutePath.isInside(it.absolutePath) }) {
                    throw IOException("存储位置已断开")
                }
                raw(file, recursive)
            }
            else -> throw IOException("无法访问此文件夹，请重新授权")
        }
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
        discoverLocalFiles(root, recursive, rules, checkActive, { skipped++ }, { child ->
            val folder = ScanFolder(Uri.fromFile(child).toString(), child.name, child.absolutePath)
            directories[folder.uri] = folder
        }) { file, attrs ->
            val path = file.absolutePath
            val stamp = FileFingerprint(path, attrs.size(), attrs.lastModifiedTime().toMillis(), file.name)
            queue[path] = Candidate(stamp, ArchiveAccess.FILE, path)
        }
    }

    // A tree grant names the anchor; a child URI names a *different* current directory.
    // The same distinction applies to exclusions made directly from a folder row.
    private fun targetId(uri: Uri): String =
        if (uri.pathSegments.getOrNull(2) == "document") DocumentsContract.getDocumentId(uri)
        else DocumentsContract.getTreeDocumentId(uri)

    private fun tree(folder: ScanFolder, recursive: Boolean) {
        val tree = Uri.parse(folder.uri)
        val authority = tree.authority ?: throw IOException("文件夹授权失效")
        val rootId = targetId(tree)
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
        while (pending.isNotEmpty()) {
            checkActive()
            val (id, parent) = pending.removeLast()
            if (!visited.add(id) || exclusions.any { it.second == id } ||
                parent?.let(rules::blocks) == true) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val cursor = try {
                resolver.query(children, COLUMNS, null, null, null, signal)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                checkActive()
                null
            }
            if (cursor == null) {
                // A revoked child must not discard the other readable branches.
                if (id == rootId) throw IOException("无法读取文件夹，请检查授权")
                skipped++
                continue
            }
            cursor.use {
                if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                    !it.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()
                ) {
                    if (id == rootId) throw IOException("文件夹暂时不可用，请稍后重试")
                    skipped++
                    return@use
                }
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
                    if (path?.let(rules::blocks) == true || exclusions.any { e -> e.second == child }) continue
                    if (it.getString(mimeColumn) == Document.MIME_TYPE_DIR) {
                        if (child in visited) continue
                        if (recursive) {
                            pending.add(child to path)
                        } else {
                            val childUri = DocumentsContract.buildDocumentUriUsingTree(tree, child).toString()
                            directories[childUri] = ScanFolder(childUri, name, path)
                        }
                        continue
                    }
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
                    queue[identity] = Candidate(stamp, ArchiveAccess.CONTENT, uri)
                }
            }
        }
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
