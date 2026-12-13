package com.example.mhtmllens.storage

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.example.mhtmllens.scanner.ScanFolder
import com.example.mhtmllens.scanner.ScanRules
import com.example.mhtmllens.scanner.isInside
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Android's external-storage provider has file-like document IDs. Other
 * providers are opaque: never infer ancestry from names or ID prefixes. */
internal class StorageLocations(private val context: Context) {
    @Suppress("DEPRECATION")
    val downloads: File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    @Suppress("DEPRECATION")
    val volumes: Map<String, File> by lazy {
        val roots = mutableMapOf("primary" to Environment.getExternalStorageDirectory())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.getSystemService(StorageManager::class.java)?.storageVolumes.orEmpty().forEach { volume ->
                if (volume.state == Environment.MEDIA_MOUNTED || volume.state == Environment.MEDIA_MOUNTED_READ_ONLY) {
                    val root = volume.directory ?: return@forEach
                    val id = if (volume.isPrimary) "primary" else volume.uuid ?: return@forEach
                    roots[id] = root
                }
            }
        }
        roots
    }

    fun localPath(authority: String?, id: String): String? {
        if (authority == "com.android.providers.downloads.documents") {
            if (id == "downloads") return downloads.absolutePath
            if (id.startsWith("raw:")) {
                return File(id.removePrefix("raw:")).normalize().absolutePath
                    .takeIf { it.isInside(downloads.absolutePath) }
            }
        }
        if (authority != "com.android.externalstorage.documents" || ':' !in id) return null
        val root = volumes.entries.firstOrNull { it.key.equals(id.substringBefore(':'), ignoreCase = true) }
            ?.value ?: return null
        return File(root, id.substringAfter(':')).normalize().absolutePath.takeIf { it.isInside(root.absolutePath) }
    }

    // Android's Downloads picker can return an opaque MediaStore document ID.
    // Ask the platform for its location once, not once per file in the tree.
    private fun downloadsPath(uri: Uri, id: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            uri.authority != "com.android.providers.downloads.documents") return null
        return runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(uri, id)
            val media = MediaStore.getMediaUri(context, doc) ?: return null
            val columns = arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME)
            context.contentResolver.query(media, columns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val relative = cursor.getString(0) ?: return null
                val name = cursor.getString(1) ?: return null
                localPath("com.android.externalstorage.documents", "primary:" + relative + name)
                    ?.takeIf { it.isInside(downloads.absolutePath) }
            }
        }.getOrNull()
    }

    fun describe(uri: Uri, queryName: Boolean = true): ScanFolder {
        val id = if (uri.pathSegments.getOrNull(2) == "document") DocumentsContract.getDocumentId(uri)
            else DocumentsContract.getTreeDocumentId(uri)
        val path = localPath(uri.authority, id) ?: if (queryName) downloadsPath(uri, id) else null
        val label = path ?: (if (queryName) runCatching {
            DocumentFile.fromTreeUri(context, uri)?.name
        }.getOrNull() else null) ?: id
        return ScanFolder(uri.toString(), label, path)
    }
}

/** Keep user choices separate from the rebuildable, potentially large scan cache. */
internal class ScanFolderStore(context: Context) {
    private val prefs = context.getSharedPreferences("scan-folders", Context.MODE_PRIVATE)

    fun load(legacyTrees: Set<String>, locations: StorageLocations): ScanRules {
        val saved = prefs.getString("rules", null)
        if (saved == null) {
            val migrated = legacyTrees.mapNotNull { stored ->
                runCatching { locations.describe(Uri.parse(stored), queryName = false) }.getOrNull()
            }
            return ScanRules(included = migrated).also(::save)
        }
        // A broken exclusion list must not silently become "scan everything".
        val json = JSONObject(saved)
        fun folders(key: String): List<ScanFolder> {
            val array = json.getJSONArray(key)
            return List(array.length()) { i ->
                val row = array.getJSONObject(i)
                ScanFolder(row.getString("uri"), row.getString("label"), row.optString("path").ifEmpty { null })
            }
        }
        return ScanRules(folders("included"), folders("excluded"))
    }

    fun save(rules: ScanRules) {
        fun encode(folders: List<ScanFolder>) = JSONArray().apply {
            for (folder in folders) {
                put(JSONObject().put("uri", folder.uri).put("label", folder.label).put("path", folder.localPath ?: ""))
            }
        }
        val json = JSONObject().put("included", encode(rules.included)).put("excluded", encode(rules.excluded))
        prefs.edit().putString("rules", json.toString()).apply()
    }
}
