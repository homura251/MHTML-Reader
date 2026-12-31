package com.example.mhtmllens.browser

import com.example.mhtmllens.mhtml.MhtmlParser
import com.example.mhtmllens.model.ArchiveAccess
import com.example.mhtmllens.model.ArchiveFormat
import com.example.mhtmllens.model.ArchiveItem
import com.example.mhtmllens.scanner.ArchiveScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPageTest {
    private val source = "https://example.org/dir/page.html"
    private val bytes = """
        Content-Type: multipart/related; boundary=doc

        --doc
        Content-Type: text/html
        Content-Location: $source

        <html><head></head><body>中文<img src="saved.png"><script src="missing.js"></script></body></html>
        --doc
        Content-Type: image/png
        Content-Location: saved.png
        Content-ID: <saved>

        pixel
        --doc--
    """.trimIndent().toByteArray()
    private val archive = MhtmlParser.parse(bytes)
    private val page = ReaderPage(archive)

    @Test
    fun extensionlessArchiveDeliversHtmlAndPreservesScriptReferences() {
        val name = "chrome-snapshot"
        val size = bytes.size.toLong()
        val format = ArchiveScanner.detectFormat(bytes, name, size)
        assertEquals(ArchiveFormat.MHTML, format)
        val item = ArchiveItem("id", name, name, ArchiveAccess.FILE, requireNotNull(format), size, 0, name)
        val document = requireNotNull(ArchiveScanner.readDocument(item) { bytes.inputStream() })
        val reader = ReaderPage(document)
        val (charset, input) = reader.openRoot(document.rootCharset)
        val body = input.bufferedReader().use { it.readText() }
        assertEquals("UTF-8", charset)
        assertTrue(body.startsWith("<html>"))
        assertTrue(body.contains("<base href=\"$source\">"))
        assertTrue(body.contains("中文"))
        assertTrue(body.contains("<script src=\"missing.js\"></script>"))
        assertFalse(body.contains("--doc"))
        assertNull(reader.findPart("https://example.org/dir/missing.js"))
        assertEquals("image/png", reader.findPart("https://example.org/dir/saved.png")?.mimeType)
    }

    @Test
    fun localPagesDoNotAssumeSiteOrOtherArchiveOrigins() {
        assertNotEquals(source, page.localUrl)
        assertNotEquals(ReaderPage(archive).localUrl, page.localUrl)
        assertTrue(page.isLocal(page.localUrl + "#section"))
        assertFalse(page.isLocal(source))
        assertEquals("<base href=\"$source\">", page.baseTag(archive.rootHtml, source))
    }

    @Test
    fun preservesBaseHrefAndEscapesMetadata() {
        assertEquals("", page.baseTag("<base href='https://cdn.example.org/'>", source))
        assertEquals("<base href=\"https://example.org/img/\">", page.baseTag("<BASE href='../img/'>", source))
        assertEquals("", page.baseTag("", "file:///private/example.html"))
        assertEquals("<base href=\"$source?x=1&amp;y=&quot;&lt;&gt;\">", page.baseTag("", "$source?x=1&y=\"<>"))
    }

    @Test
    fun resourcesPreferSavedPartsAndLeaveMissingUrlsToWebView() {
        assertEquals("image/png", page.findPart("https://example.org/dir/saved.png")?.mimeType)
        assertEquals("image/png", page.findPart("cid:saved")?.mimeType)
        assertNull(page.findPart("https://example.org/dir/missing.js"))
        val html = MhtmlParser.HtmlDocument("<html>".toByteArray(), "file.html") {
            error("A subresource must not open the main document")
        }
        assertNull(ReaderPage(html).findPart("https://example.org/avatar.png"))
    }

    @Test
    fun onlyUserActivatedWebLinksCanLeaveTheReader() {
        assertTrue(page.canOpenLink("https://example.org/other", true))
        assertTrue(page.canOpenLink("http://example.org/other", true))
        assertFalse(page.canOpenLink("https://example.org/redirect", false))
        for (url in listOf(page.localUrl + "#top", "file:///data", "content://test", "intent://app", "custom:open")) {
            assertFalse(url, page.canOpenLink(url, true))
        }
    }
}
