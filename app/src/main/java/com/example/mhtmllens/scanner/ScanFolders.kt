package com.example.mhtmllens.scanner

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

enum class ScanScope { DOWNLOADS, FOLDERS, ALL }

data class ScanFolder(val uri: String, val label: String, val localPath: String? = null)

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
    onSkipped: (File) -> Unit,
    onListed: (File) -> Unit = {},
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
            onSkipped(dir)
            continue
        }
        onListed(dir)
        for (file in children) {
            checkActive()
            val attrs = try {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: IOException) {
                onSkipped(file)
                continue
            } catch (_: SecurityException) {
                onSkipped(file)
                continue
            }
            if (attrs.isDirectory) {
                // Check before even listing a child. Private app trees aren't scan roots.
                if (recursive && !rules.blocks(file.absolutePath) &&
                    !(dir.parentFile == root && dir.name == "Android" &&
                        file.name in setOf("data", "obb"))
                ) pending.add(file)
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
