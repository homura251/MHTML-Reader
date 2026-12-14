package com.example.mhtmllens.storage

import android.content.Context
import com.example.mhtmllens.model.ArchiveAccess
import com.example.mhtmllens.model.ArchiveFormat
import com.example.mhtmllens.model.ArchiveItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class FileFingerprint(
    val path: String,
    val sizeBytes: Long,
    val modifiedMillis: Long,
    val displayName: String = ""
)

data class ArchiveIndexSnapshot(
    val archives: List<ArchiveItem> = emptyList(),
    val fingerprints: Map<String, FileFingerprint> = emptyMap(),
    val lastDownloadsScanMillis: Long = 0L,
    val treeFiles: Map<String, Set<String>> = emptyMap(),
    val filesChecked: Int = fingerprints.size
)

class ArchiveIndexStore(context: Context, wide: Boolean = false) {
    // Full-device fingerprints can dwarf the Downloads index. Never parse them on startup.
    private val indexFile = if (wide) File(context.cacheDir, "archive-wide-v1.json")
        else File(context.filesDir, "archive-index-v2.json")

    fun load(): ArchiveIndexSnapshot {
        if (!indexFile.isFile) return ArchiveIndexSnapshot()
        return runCatching {
            val root = JSONObject(indexFile.readText(Charsets.UTF_8))
            val current = root.optInt("detectorVersion", 0) == DETECTOR_VERSION
            val archives = mutableListOf<ArchiveItem>()
            val archiveArray = root.optJSONArray("archives") ?: JSONArray()

            for (i in 0 until archiveArray.length()) {
                val obj = archiveArray.optJSONObject(i) ?: continue
                val access = runCatching {
                    ArchiveAccess.valueOf(obj.optString("access"))
                }.getOrNull() ?: continue
                val format = runCatching {
                    ArchiveFormat.valueOf(obj.optString("format"))
                }.getOrDefault(ArchiveFormat.MHTML)
                val locator = obj.optString("locator")
                if (locator.isBlank()) continue
                // Reclassify filesystem entries and both positive/negative fingerprints
                // once when signatures change. Preserve manually granted SAF entries;
                // verify them before open and replace them when their folder is rescanned.
                if (!current && access == ArchiveAccess.FILE) continue

                archives += ArchiveItem(
                    id = obj.optString("id").ifBlank {
                        if (access == ArchiveAccess.FILE) "file:$locator" else "content:$locator"
                    },
                    displayName = obj.optString("displayName").ifBlank { File(locator).name },
                    locator = locator,
                    access = access,
                    format = format,
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    modifiedMillis = obj.optLong("modifiedMillis", 0L),
                    title = obj.optString("title").ifBlank {
                        obj.optString("displayName", "Offline document")
                    },
                    sourceUrl = obj.optString("sourceUrl").takeIf { it.isNotBlank() },
                    hasExtension = obj.optBoolean("hasExtension", false)
                )
            }

            val fingerprints = linkedMapOf<String, FileFingerprint>()
            val fileArray = if (current) root.optJSONArray("fingerprints") ?: JSONArray() else JSONArray()
            for (i in 0 until fileArray.length()) {
                val obj = fileArray.optJSONObject(i) ?: continue
                val path = obj.optString("path")
                if (path.isBlank()) continue
                fingerprints[path] = FileFingerprint(
                    path = path,
                    sizeBytes = obj.optLong("sizeBytes", -1L),
                    modifiedMillis = obj.optLong("modifiedMillis", -1L),
                    displayName = obj.optString("displayName")
                )
            }

            val trees = linkedMapOf<String, Set<String>>()
            root.optJSONObject("treeFiles")?.let { map ->
                map.keys().forEach { uri ->
                    val members = map.optJSONArray(uri) ?: return@forEach
                    trees[uri] = (0 until members.length())
                        .map { members.optString(it) }.filter { it.isNotBlank() }.toSet()
                }
            }
            ArchiveIndexSnapshot(
                archives = archives.sortedByDescending { it.modifiedMillis },
                fingerprints = fingerprints,
                lastDownloadsScanMillis = if (current && root.optInt("version") >= 4)
                    root.optLong("lastDownloadsScanMillis", 0L) else 0L,
                treeFiles = trees,
                filesChecked = root.optInt("filesChecked", fingerprints.size)
            )
        }.getOrElse {
            ArchiveIndexSnapshot()
        }
    }

    fun save(snapshot: ArchiveIndexSnapshot) {
        val root = JSONObject()
            .put("version", 4)
            .put("detectorVersion", DETECTOR_VERSION)
            .put("lastDownloadsScanMillis", snapshot.lastDownloadsScanMillis)
            .put("filesChecked", snapshot.filesChecked)

        val archives = JSONArray()
        snapshot.archives.forEach { item ->
            archives.put(
                JSONObject()
                    .put("id", item.id)
                    .put("displayName", item.displayName)
                    .put("locator", item.locator)
                    .put("access", item.access.name)
                    .put("format", item.format.name)
                    .put("sizeBytes", item.sizeBytes)
                    .put("modifiedMillis", item.modifiedMillis)
                    .put("title", item.title)
                    .put("sourceUrl", item.sourceUrl ?: "")
                    .put("hasExtension", item.hasExtension)
            )
        }
        root.put("archives", archives)

        val fingerprints = JSONArray()
        snapshot.fingerprints.values.forEach { stamp ->
            fingerprints.put(
                JSONObject()
                    .put("path", stamp.path)
                    .put("sizeBytes", stamp.sizeBytes)
                    .put("modifiedMillis", stamp.modifiedMillis)
                    .put("displayName", stamp.displayName)
            )
        }
        root.put("fingerprints", fingerprints)
        val treeFiles = JSONObject()
        snapshot.treeFiles.forEach { (uri, members) ->
            treeFiles.put(uri, JSONArray(members))
        }
        root.put("treeFiles", treeFiles)

        val temp = File(indexFile.parentFile, indexFile.name + ".tmp")
        temp.writeText(root.toString(), Charsets.UTF_8)
        if (!temp.renameTo(indexFile)) {
            indexFile.writeText(root.toString(), Charsets.UTF_8)
            temp.delete()
        }
    }

    private companion object {
        const val DETECTOR_VERSION = 1
    }
}
