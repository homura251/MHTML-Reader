package com.example.mhtmllens.mhtml

import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Signature for automatic indexing, not a general MIME/HTML validator.
 * Verify structure from the beginning of the document, never from arbitrary file contents.
 */
internal object ArchiveSignature {
    enum class Format { HTML, MHTML }
    const val INITIAL_BYTES = 4 * 1024
    const val PROBE_BYTES = 32 * 1024
    private val mimeField = Regex("^[A-Za-z0-9-]+:[ \\t]*.*")
    private val htmlDoctype = Regex("""(?is)\A<!doctype[ \t\r\n]+html(?:[ \t\r\n][^>]*)?>""")
    private val htmlRoot = Regex("""(?i)\A<html(?=[ \t\r\n/>])[^>]*>""")
    private val inferredHtmlStart = Regex("""(?is)\A<(?:head|body|title|meta|link|base|style|script|noscript|template|main|article|section|header|nav|h[1-6]|p|div|ul|ol|table|figure)(?=[ \t\r\n/>])[^>]*>""")
    private val headOrBody = Regex("""(?i)\A<(?:head|body)(?=[ \t\r\n/>])[^>]*>""")
    private val partHeaders = Regex("(?m)^([A-Za-z0-9-]+):[^\\n]*")
    private val boundaryParameter = Regex("""(?i)(?:^|;)\s*boundary\s*=\s*(?:"([^"\r\n]+)"|([^\s;]+))""")

    fun readCandidate(stream: InputStream): ByteArray? {
        // Allocate the larger buffer only for a plausible candidate. Most non-web
        // downloads never pay for a full prefix, decoding or title extraction.
        val first = ByteArray(INITIAL_BYTES)
        val count = stream.fill(first, 0)
        if (count == 0) return null
        val prefix = if (count == first.size) first else first.copyOf(count)
        if (!couldBeArchive(prefix)) return null
        if (count < INITIAL_BYTES) return prefix
        val candidate = first.copyOf(PROBE_BYTES)
        return candidate.copyOf(stream.fill(candidate, count))
    }

    fun detect(prefix: ByteArray, allowHtmlFragment: Boolean = false): Format? = when {
        isMhtml(prefix) -> Format.MHTML
        isHtml(prefix, allowHtmlFragment) -> Format.HTML
        else -> null
    }

    fun isHtml(prefix: ByteArray, allowHtmlFragment: Boolean = false): Boolean {
        val text = htmlText(prefix).trimStart()
        if (text.any { it == '\u0000' || it in '\u0001'..'\u0008' }) return false
        val body = stripHtmlPrologue(text) ?: return false
        val docType = htmlDoctype.find(body)
        if (docType != null) {
            val after = stripHtmlPrologue(body.substring(docType.range.last + 1).trimStart())
                ?: return false
            return htmlRoot.containsMatchIn(after) || inferredHtmlStart.containsMatchIn(after)
        }
        if (htmlRoot.containsMatchIn(body)) return true
        return allowHtmlFragment && headOrBody.containsMatchIn(body)
    }

    fun isMhtml(prefix: ByteArray): Boolean {
        if (prefix.isEmpty() || !firstMimeLine(prefix)) return false
        val ascii = prefix.copyOf(minOf(prefix.size, PROBE_BYTES))
            .toString(StandardCharsets.ISO_8859_1).replace("\r\n", "\n")
        val separator = ascii.indexOf("\n\n")
        if (separator == -1) return false
        val top = headers(ascii.substring(0, separator)) ?: return false
        val type = top["content-type"] ?: return false
        if (!type.substringBefore(';').trim().equals("multipart/related", ignoreCase = true)) return false
        val match = boundaryParameter.find(type) ?: return false
        val boundary = match.groupValues[1].ifEmpty { match.groupValues[2] }
        if (boundary.length !in 1..70) return false

        // A message may be multipart/related too. Require an actual matching
        // boundary and an HTML part with an archive location, not just headers.
        val marker = Regex("(?m)^--" + Regex.escape(boundary) + "[ \\t]*\\n")
        val body = ascii.substring(separator + 2)
        val parts = marker.findAll(body).iterator()
        if (!parts.hasNext()) return false
        while (parts.hasNext()) {
            val start = parts.next().range.last + 1
            val end = body.indexOf("\n\n", start)
            if (end == -1) break
            val headerBlock = body.substring(start, end)
            // An attached message or arbitrary body text is not a MIME part header.
            if (!partHeaders.containsMatchIn(headerBlock)) continue
            val part = headers(headerBlock) ?: continue
            if (part["content-type"]?.substringBefore(';')?.trim()
                    ?.equals("text/html", ignoreCase = true) == true &&
                (part.containsKey("content-location") || top.containsKey("snapshot-content-location"))) return true
        }
        return false
    }

    private fun headers(block: String): Map<String, String>? {
        val fields = linkedMapOf<String, String>()
        var current: String? = null
        for (line in block.lineSequence()) {
            if (line.startsWith(' ') || line.startsWith('\t')) {
                val key = current ?: return null
                fields[key] = fields.getValue(key) + " " + line.trim()
            } else {
                if (!mimeField.matches(line)) return null
                current = line.substringBefore(':').lowercase()
                fields[current] = line.substringAfter(':').trim()
            }
        }
        return fields
    }

    private fun couldBeArchive(prefix: ByteArray): Boolean {
        val html = htmlText(prefix).trimStart()
        // Comments/prologues are allowed to span the short read. The larger
        // bounded probe must still contain an actual document start.
        return html.startsWith('<') || (html.isEmpty() && prefix.size == INITIAL_BYTES) ||
            firstMimeLine(prefix)
    }

    private fun firstMimeLine(prefix: ByteArray): Boolean {
        val limit = minOf(prefix.size, 1024)
        val end = (0 until limit).firstOrNull { prefix[it] == '\n'.code.toByte() } ?: limit
        return mimeField.matches(prefix.copyOfRange(0, end).toString(StandardCharsets.ISO_8859_1).removeSuffix("\r"))
    }

    private fun htmlText(prefix: ByteArray): String {
        val length = minOf(prefix.size, PROBE_BYTES)
        val a = prefix.getOrNull(0)?.toInt()?.and(255)
        val b = prefix.getOrNull(1)?.toInt()?.and(255)
        val c = prefix.getOrNull(2)?.toInt()?.and(255)
        val charset = when {
            a == 0xff && b == 0xfe -> StandardCharsets.UTF_16LE
            a == 0xfe && b == 0xff -> StandardCharsets.UTF_16BE
            a == 0xef && b == 0xbb && c == 0xbf -> StandardCharsets.UTF_8
            else -> StandardCharsets.ISO_8859_1
        }
        return String(prefix, 0, length, charset).removePrefix("\uFEFF")
    }

    private fun stripHtmlPrologue(text: String): String? {
        var remaining = text
        var xmlAllowed = true
        repeat(32) {
            when {
                remaining.startsWith("<!--") -> {
                    val end = remaining.indexOf("-->")
                    if (end < 0) return null
                    remaining = remaining.substring(end + 3).trimStart()
                    xmlAllowed = false
                }
                xmlAllowed && remaining.startsWith("<?xml", ignoreCase = true) -> {
                    val end = remaining.indexOf("?>")
                    if (end < 0) return null
                    remaining = remaining.substring(end + 2).trimStart()
                    xmlAllowed = false
                }
                else -> return remaining
            }
        }
        return null
    }

    private fun InputStream.fill(buffer: ByteArray, from: Int): Int {
        var total = from
        while (total < buffer.size) {
            val count = read(buffer, total, buffer.size - total)
            if (count <= 0) break
            total += count
        }
        return total
    }
}
