package com.example.mhtmllens.browser

import com.example.mhtmllens.mhtml.MhtmlParser
import java.io.InputStream
import java.net.URI
import java.nio.charset.Charset
import java.util.UUID

/**
 * Give each saved page its own origin. Use Content-Location only to resolve
 * relative references so local scripts cannot inherit a live site's origin.
 */
internal class ReaderPage(val document: MhtmlParser.Document) {
    private val scheme = if (document.rootUrl?.startsWith("http://", true) == true) "http" else "https"
    private val origin = "$scheme://${UUID.randomUUID()}.invalid/"
    val localUrl = origin + "index.html"

    // All main documents reach WebView as text/html. Only MHTML needs
    // MIME decoding and a base URL. Standalone HTML stays a file stream.
    fun openRoot(charset: String): Pair<String, InputStream> = when (document) {
        is MhtmlParser.HtmlDocument -> charset to document.openStream()
        is MhtmlParser.Archive -> {
            val html = if (charset == document.rootCharset) {
                document.rootHtml
            } else {
                String(document.root.bytes, Charset.forName(charset))
            }
            "UTF-8" to forceUtf8Html(html, baseTag(html, document.rootUrl)).byteInputStream()
        }
    }

    fun isLocal(url: String) = url.substringBefore('#') == localUrl

    fun findPart(url: String) = (document as? MhtmlParser.Archive)?.findPart(url)

    fun canOpenLink(url: String, userGesture: Boolean): Boolean =
        userGesture && isWebUrl(url) && !url.startsWith(origin)

    fun baseTag(html: String, location: String?): String {
        if (location == null || !isWebUrl(location)) return ""
        // An existing absolute base wins. A relative base needs the source
        // location now that the document itself has an isolated URL.
        val base = baseHref.find(html)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
        val resolved = if (base == null) location else {
            if (isWebUrl(base)) return ""
            runCatching { URI(location).resolve(base.replace("&amp;", "&")).toString() }.getOrNull()
                ?.takeIf(::isWebUrl) ?: return ""
        }
        val escaped = resolved.replace("&", "&amp;").replace("\"", "&quot;")
            .replace("<", "&lt;").replace(">", "&gt;")
        return "<base href=\"$escaped\">"
    }

    private companion object {
        val baseHref = Regex(
            """<base\s[^>]*?\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""",
            RegexOption.IGNORE_CASE
        )
        fun isWebUrl(url: String) = url.startsWith("https://", true) || url.startsWith("http://", true)
    }
}

/**
 * WebView no longer has to guess the original character encoding. We decode the
 * source bytes ourselves and re-emit a UTF-8 document with an explicit, first meta.
 */
internal fun forceUtf8Html(html: String, base: String = ""): String {
    val metadata = "<meta charset=\"utf-8\">$base"
    val withoutCharsetMeta = html.replace(
        Regex("<meta\\b[^>]*(?:charset\\s*=|http-equiv\\s*=\\s*['\"]?content-type)[^>]*>", RegexOption.IGNORE_CASE),
        ""
    )
    val head = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE)
    val match = head.find(withoutCharsetMeta)
    return if (match != null) {
        withoutCharsetMeta.replaceRange(match.range.last + 1, match.range.last + 1, metadata)
    } else {
        metadata + withoutCharsetMeta
    }
}
