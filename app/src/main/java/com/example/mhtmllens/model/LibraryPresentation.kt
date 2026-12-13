package com.example.mhtmllens.model

import com.example.mhtmllens.scanner.ScanScope

internal enum class LibraryFilter(val label: String) {
    ALL("全部"), MHTML("MHTML"), HTML("HTML"), NO_EXTENSION("无后缀"), NAMED("有后缀")
}

internal fun List<ArchiveItem>.filterOptions(): Map<LibraryFilter, String> {
    val noExtension = count { !it.hasExtension }
    val mhtml = count { it.format == ArchiveFormat.MHTML }
    return LibraryFilter.entries.associateWith { filter ->
        val count = when (filter) {
            LibraryFilter.ALL -> size
            LibraryFilter.MHTML -> mhtml
            LibraryFilter.HTML -> size - mhtml
            LibraryFilter.NO_EXTENSION -> noExtension
            LibraryFilter.NAMED -> size - noExtension
        }
        "${filter.label} $count"
    }
}

internal fun List<ArchiveItem>.matching(query: String, filter: LibraryFilter): List<ArchiveItem> {
    val q = query.trim()
    if (q.isEmpty() && filter == LibraryFilter.ALL) return this
    return this.filter { item ->
        val matches = when (filter) {
            LibraryFilter.ALL -> true
            LibraryFilter.MHTML -> item.format == ArchiveFormat.MHTML
            LibraryFilter.HTML -> item.format == ArchiveFormat.HTML
            LibraryFilter.NO_EXTENSION -> !item.hasExtension
            LibraryFilter.NAMED -> item.hasExtension
        }
        matches && (q.isEmpty() || item.title.contains(q, ignoreCase = true) ||
            item.displayName.contains(q, ignoreCase = true) ||
            item.sourceUrl.orEmpty().contains(q, ignoreCase = true))
    }
}

internal enum class EmptyReason { NO_MATCH, DOWNLOADS_EXCLUDED, NEEDS_ACCESS, DOWNLOADS, FOLDERS, ALL }

internal fun emptyReason(
    hasPages: Boolean, scope: ScanScope, canReadDownloads: Boolean, downloadsExcluded: Boolean
): EmptyReason = when {
    hasPages -> EmptyReason.NO_MATCH
    scope == ScanScope.FOLDERS -> EmptyReason.FOLDERS
    scope == ScanScope.ALL -> EmptyReason.ALL
    downloadsExcluded -> EmptyReason.DOWNLOADS_EXCLUDED
    !canReadDownloads -> EmptyReason.NEEDS_ACCESS
    else -> EmptyReason.DOWNLOADS
}
