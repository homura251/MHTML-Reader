package com.example.mhtmllens.mhtml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class ArchiveSignatureTest {
    @Test
    fun recognizesHtmlStartWithBomAndComments() {
        val utf8 = "\uFEFF \n<!-- saved locally -->\n<!DOCTYPE html><html><body>中文</body></html>"
            .toByteArray(Charsets.UTF_8)
        val utf16 = "\uFEFF<!DOCTYPE html><html><body>中文</body></html>".toByteArray(Charsets.UTF_16LE)
        assertEquals(ArchiveSignature.Format.HTML, ArchiveSignature.detect(utf8))
        assertEquals(ArchiveSignature.Format.HTML, ArchiveSignature.detect(utf16))
    }

    @Test
    fun recognizesDocumentWithDoctypeAndOmittedOptionalTags() {
        val text = "<!DOCTYPE HTML><!-- export --><meta charset='utf-8'><title>Offline</title><p>中文"
        assertTrue(MhtmlParser.looksLikeHtml(text.toByteArray()))
    }

    @Test
    fun rejectsMarkupInLogsSourceJsonAndAfterUnrelatedRoot() {
        val cases = listOf(
            "Documentation: use <html><head><body> in the example.",
            "{\"template\": \"<html><head><body>\"}",
            "<not-web><html><head><body>",
            "<html-template><head><body>",
            "%PDF-1.7\n<html><head><body>",
            "<html\u0000><head><body>",
            "<html -- missing closing bracket",
            "<!DOCTYPE html> This is a line of notes, not a page."
        )
        for (text in cases) {
            assertNull("Unexpected signature for $text", ArchiveSignature.detect(text.toByteArray()))
        }
    }

    @Test
    fun htmlHeadOrBodySnippetNeedsHtmlFilenameHint() {
        val body = "<body><p>Offline export</p></body>".toByteArray()
        assertNull(ArchiveSignature.detect(body))
        assertEquals(ArchiveSignature.Format.HTML, ArchiveSignature.detect(body, allowHtmlFragment = true))
    }

    @Test
    fun rejectsMimeMarkerQuotesAndNonWebRelatedMessages() {
        val markerNote = "From: <Saved by Blink>\nSnapshot-Content-Location: https://example.org/\n" +
            "MIME-Version: 1.0\nContent-Type: multipart/related; boundary=\"doc\"\n\n" +
            "This file is documentation; it has no MIME parts."
        val imageMessage = "MIME-Version: 1.0\nContent-Type: multipart/related; boundary=\"doc\"\n\n" +
            "--doc\nContent-Type: image/png\n\nbytes\n--doc--"
        val quotedHtmlMail = "MIME-Version: 1.0\nContent-Type: multipart/related; boundary=\"doc\"\n\n" +
            "--doc\nContent-Type: text/html\nContent-ID: <email>\n\n<html></html>\n--doc--"
        listOf(markerNote, imageMessage, quotedHtmlMail, "Journal excerpt:\n$markerNote").forEach {
            assertFalse(MhtmlParser.looksLikeMhtml(it.toByteArray()))
        }
    }

    @Test
    fun ordinaryDownloadsStopAfterFourKiB() {
        val stream = CountingInputStream(ByteArray(1_024 * 1_024) { 0x10 })
        assertNull(ArchiveSignature.readCandidate(stream))
        assertEquals(4 * 1024, stream.readBytes)
    }

    @Test
    fun plausibleDocumentsGetBoundedSecondRead() {
        val document = "\uFEFF<!-- ${"x".repeat(9_000)} -->\n<html><head><title>Archive</title></head></html>"
        val stream = CountingInputStream((document + "x".repeat(1_024 * 1_024)).toByteArray())
        val prefix = requireNotNull(ArchiveSignature.readCandidate(stream))
        assertEquals(32 * 1024, stream.readBytes)
        assertTrue(MhtmlParser.looksLikeHtml(prefix))
    }

    private class CountingInputStream(bytes: ByteArray) : InputStream() {
        private val data = ByteArrayInputStream(bytes)
        var readBytes = 0
            private set

        override fun read(): Int = data.read().also { if (it >= 0) readBytes++ }

        override fun read(target: ByteArray, offset: Int, length: Int): Int =
            data.read(target, offset, length).also { if (it > 0) readBytes += it }
    }
}
