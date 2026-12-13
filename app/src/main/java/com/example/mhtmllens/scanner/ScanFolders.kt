package com.example.mhtmllens.scanner

import com.example.mhtmllens.storage.ArchiveIndexSnapshot
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

enum class ScanScope { DOWNLOADS, FOLDERS, ALL }

/** For SAF children uri identifies this *document* under the selected tree.
 * Only the original tree URI owns the persisted permission. */
data class ScanFolder(val uri: String, val label: String, val localPath: String? = null) {
    val grantUri: String?
        get() {
            if (!uri.startsWith("content://")) return null
            val start = uri.indexOf("/tree/", startIndex = "content://".length)
            if (start < 0) return null
            // Document IDs are opaque, escaped path segments, not filesystem paths.
            val end = uri.indexOf('/', start + "/tree/".length)
            return (if (end < 0) uri else uri.substring(0, end))
                .substringBefore('?').substringBefore('#')
        }
}

data class ScanRules(
    val included: List<ScanFolder> = emptyList(),
    val excluded: List<ScanFolder> = emptyList()
) {
    fun add(folder: ScanFolder, exclude: Boolean): ScanRules {
        fun List<ScanFolder>.upsert() = filterNot { it.uri == folder.uri } + folder
        return if (exclude) copy(excluded = excluded.upsert()) else copy(included = included.upsert())
    }

    fun remove(folder: ScanFolder, exclude: Boolean): ScanRules =
        if (exclude) copy(excluded = excluded - folder) else copy(included = included - folder)

    // A saved exclusion may still need its grant for the provider's isChildDocument,
    // but that alone never makes its former parent a browsable source.
    fun includesGrant(grant: String): Boolean = included.any { it.grantUri == grant }

    fun referencesGrant(grant: String): Boolean =
        includesGrant(grant) || excluded.any { it.grantUri == grant }

    fun blocks(folder: ScanFolder): Boolean =
        excluded.any { it.uri == folder.uri } || folder.localPath?.let { blocks(it) } == true

    fun blocks(path: String): Boolean = excluded.any { folder ->
        folder.localPath?.let { path.isInside(it) } == true
    }
}

internal fun String.isInside(directory: String): Boolean =
    this == directory || startsWith(directory.trimEnd('/') + "/")

/** No followed links (including links into excluded directories) and no depth cutoff.
 * An unreadable top-level location is not an empty, successfully scanned library. */
internal fun discoverLocalFiles(
    root: File,
    recursive: Boolean,
    rules: ScanRules,
    checkActive: () -> Unit,
    onSkipped: () -> Unit,
    onDirectory: (File) -> Unit = {},
    onFile: (File, BasicFileAttributes) -> Unit
) {
    val pending = ArrayDeque<File>()
    pending.add(root)
    while (pending.isNotEmpty()) {
        checkActive()
        val dir = pending.removeLast()
        if (rules.blocks(dir.absolutePath) || Files.isSymbolicLink(dir.toPath())) continue
        val children = try {
            dir.listFiles()
        } catch (_: SecurityException) {
            null
        }
        if (children == null) {
            if (dir == root) throw IOException("无法访问 " + root.name)
            onSkipped()
            continue
        }
        for (file in children) {
            checkActive()
            val attrs = try {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: IOException) {
                onSkipped()
                continue
            } catch (_: SecurityException) {
                onSkipped()
                continue
            }
            if (attrs.isDirectory) {
                // Check before even listing a child. Private app trees aren't scan roots.
                if (rules.blocks(file.absolutePath)) continue
                if (dir.parentFile == root && dir.name == "Android" &&
                    file.name in setOf("data", "obb")) continue
                if (recursive) pending.add(file) else onDirectory(file)
            } else if (attrs.isRegularFile) {
                onFile(file, attrs)
            }
        }
    }
}

/** Compare roots from the SAME provider. A revoked exclusion grant, or a
 * provider without ancestry support, must not break every other saved root.
 * Exact IDs are also checked while visiting children, without using that grant. */
internal fun isBlockedRoot(
    id: String,
    path: String?,
    excludedId: String,
    excludedPath: String?,
    isDescendant: () -> Boolean
): Boolean {
    if (id == excludedId) return true
    if (path != null && excludedPath != null) return path.isInside(excludedPath)
    return try {
        isDescendant()
    } catch (cancelled: java.util.concurrent.CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        false
    }
}

/** Metadata is re-enumerated on entry. Only unchanged file signatures are reused,
 * and a very large folder cannot evict the whole navigation history. */
internal class FolderCache(
    private val maxFolders: Int = 8,
    private val maxEntriesPerFolder: Int = 2_048
) {
    private val saved = LinkedHashMap<String, ArchiveIndexSnapshot>(maxFolders, 0.75f, true)

    @Synchronized
    fun get(key: String): ArchiveIndexSnapshot? = saved[key]

    @Synchronized
    fun put(key: String, snapshot: ArchiveIndexSnapshot) {
        if (snapshot.archives.size > maxEntriesPerFolder || snapshot.fingerprints.size > maxEntriesPerFolder) {
            saved.remove(key)
            return
        }
        saved[key] = snapshot
        if (saved.size > maxFolders) saved.remove(saved.keys.first())
    }
}
