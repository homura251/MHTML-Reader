package com.example.mhtmllens.model

import com.example.mhtmllens.scanner.ScanScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LibraryPresentationTest {
    private val web = ArchiveItem(
        id = "1", displayName = "Saved.MHTML", locator = "/old", access = ArchiveAccess.FILE,
        sizeBytes = 200, modifiedMillis = 1, title = "离线报告", hasExtension = true,
        sourceUrl = "https://example.org/Archive"
    )
    private val plain = web.copy(
        id = "2", format = ArchiveFormat.HTML, displayName = "BOOK", title = "第二页",
        hasExtension = false, sourceUrl = null
    )
    private val pages = listOf(web, plain)

    @Test fun namesSourcesAndTextRespectActiveFilter() {
        assertSame(pages, pages.matching("   ", LibraryFilter.ALL))
        assertEquals(listOf(web), pages.matching(" 报告 ", LibraryFilter.MHTML))
        assertEquals(listOf(web), pages.matching("ExAmPlE", LibraryFilter.NAMED))
        assertEquals(listOf(plain), pages.matching("book", LibraryFilter.NO_EXTENSION))
        assertEquals(emptyList<ArchiveItem>(), pages.matching("报告", LibraryFilter.HTML))
        assertEquals(listOf("全部 2", "MHTML 1", "HTML 1", "无后缀 1", "有后缀 1"), pages.filterOptions().values.toList())
    }

    @Test fun emptyMessageDescribesTheActualScope() {
        fun reason(scope: ScanScope, hasPages: Boolean = false, access: Boolean = false, excluded: Boolean = false) =
            emptyReason(hasPages, scope, access, excluded)
        assertEquals(EmptyReason.NO_MATCH, reason(ScanScope.DOWNLOADS, hasPages = true))
        assertEquals(EmptyReason.DOWNLOADS_EXCLUDED, reason(ScanScope.DOWNLOADS, excluded = true))
        assertEquals(EmptyReason.NEEDS_ACCESS, reason(ScanScope.DOWNLOADS))
        assertEquals(EmptyReason.DOWNLOADS, reason(ScanScope.DOWNLOADS, access = true))
        assertEquals(EmptyReason.FOLDERS, reason(ScanScope.FOLDERS, excluded = true))
        assertEquals(EmptyReason.ALL, reason(ScanScope.ALL, excluded = true))
    }
}
