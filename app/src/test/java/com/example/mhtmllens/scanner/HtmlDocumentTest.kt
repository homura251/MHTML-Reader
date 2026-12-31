package com.example.mhtmllens.scanner

import com.example.mhtmllens.mhtml.ArchiveSignature
import com.example.mhtmllens.mhtml.MhtmlParser
import com.example.mhtmllens.model.ArchiveAccess
import com.example.mhtmllens.model.ArchiveFormat
import com.example.mhtmllens.model.ArchiveItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.SequenceInputStream
import java.util.Collections

class HtmlDocumentTest {
    private val item = ArchiveItem(
        id = "test", displayName = "page.html", locator = "test",
        access = ArchiveAccess.CONTENT, format = ArchiveFormat.HTML,
        sizeBytes = 0, modifiedMillis = 0, title = "", sourceUrl = null
    )

    @Test
    fun largeHtmlOnlyProbesThePrefixAndReopensFromTheStart() {
        val head = "<html><title>中文</title><body><!--".toByteArray()
        val chunk = ByteArray(1024 * 1024) { 'x'.code.toByte() }
        val tail = "-->正文末尾</body></html>".toByteArray()
        val size = head.size + 300L * chunk.size + tail.size
        var opens = 0
        var probeBytes = 0
        val document = ArchiveScanner.readDocument(item.copy(sizeBytes = size)) {
            opens++
            // Reuse one chunk to simulate a 300 MiB file even on a small test heap.
            val chunks = List(300) { ByteArrayInputStream(chunk) }
            val streams = listOf(head.inputStream()) + chunks + tail.inputStream()
            object : SequenceInputStream(Collections.enumeration(streams)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (opens == 1 && it > 0) probeBytes += it }
            }
        } as MhtmlParser.HtmlDocument

        assertEquals(1, opens)
        assertEquals(ArchiveSignature.PROBE_BYTES, probeBytes)
        assertEquals("中文", document.title)
        assertEquals("UTF-8", document.rootCharset)
        document.openStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            var last = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                last = count
            }
            assertEquals(size, total)
            assertEquals(String(tail), String(buffer, 0, last))
        }
        document.openStream().use { assertEquals('<'.code, it.read()) }
        assertEquals(3, opens)
    }

    @Test
    fun unknownSizeAndSplitUtf8CodePointDoNotCorruptTheTitle() {
        val start = "<html><title>测试</title>"
        val padding = " ".repeat(ArchiveSignature.PROBE_BYTES - start.toByteArray().size - 1)
        val bytes = (start + padding + "界</html>").toByteArray()
        val document = ArchiveScanner.readDocument(item) { bytes.inputStream() } as MhtmlParser.HtmlDocument
        assertEquals("测试", document.title)
        assertEquals("UTF-8", document.rootCharset)
        assertTrue(document.openStream().use { it.readBytes() }.contentEquals(bytes))
    }

    @Test
    fun standaloneHtmlHonorsDeclaredEncodingAndFilenameFallback() {
        val html = "<html><meta charset=GB18030><title>测试</title></html>"
        val encoded = html.toByteArray(charset("GB18030"))
        val document = ArchiveScanner.readDocument(item) { encoded.inputStream() }!!
        assertEquals("GB18030", document.rootCharset)
        assertEquals("测试", document.title)
        val fragment = ArchiveScanner.readDocument(item) { "<body>text</body>".byteInputStream() }!!
        assertEquals(item.displayName, fragment.title)
    }

    @Test
    fun sizeLimitAppliesOnlyToRealMhtmlAndFormatIsRechecked() {
        val mime = """
            Content-Type: multipart/related; boundary=doc

            --doc
            Content-Type: text/html
            Content-Location: https://example.org/

            <html><title>MHTML</title></html>
            --doc--
        """.trimIndent().toByteArray()
        val limit = ArchiveScanner.MAX_ARCHIVE_BYTES
        assertEquals(ArchiveFormat.MHTML, ArchiveScanner.detectFormat(mime, "page.html", limit))
        assertNull(ArchiveScanner.detectFormat(mime, "page.html", limit + 1))
        assertNull(ArchiveScanner.readDocument(item) { mime.inputStream() })
        assertNull(ArchiveScanner.readDocument(item) { "plain text".byteInputStream() })
        val archive = ArchiveScanner.readDocument(item.copy(format = ArchiveFormat.MHTML)) { mime.inputStream() }
        assertTrue(archive is MhtmlParser.Archive)
        assertEquals("MHTML", archive?.title)
    }
}
