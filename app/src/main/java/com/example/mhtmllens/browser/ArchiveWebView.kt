package com.example.mhtmllens.browser

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.example.mhtmllens.mhtml.MhtmlParser
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

private class BrowserTag(
    var page: ReaderPage? = null,
    var charset: String = "",
    var scripts: Boolean = true,
    var search: String = "",
    var findStep: Int = Int.MIN_VALUE
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ArchiveWebView(
    archive: MhtmlParser.Document,
    modifier: Modifier = Modifier,
    charsetOverride: String? = null,
    javaScriptEnabled: Boolean = true,
    searchQuery: String = "",
    findStep: Int = 0,
    findForward: Boolean = true,
    onFindResult: (active: Int, total: Int) -> Unit = { _, _ -> },
    onOpenLink: (Uri) -> Unit = {}
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val scriptsEnabled = javaScriptEnabled
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setBackgroundColor(Color.TRANSPARENT)
                settings.apply {
                    this.javaScriptEnabled = scriptsEnabled
                    domStorageEnabled = scriptsEnabled
                    blockNetworkLoads = false
                    allowFileAccess = false
                    allowContentAccess = false
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = false
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    mediaPlaybackRequiresUserGesture = true
                }
                webChromeClient = WebChromeClient()
                setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
                    onFindResult(activeMatchOrdinal, numberOfMatches)
                }
                tag = BrowserTag()
            }
        },
        update = { webView ->
            val tag = (webView.tag as? BrowserTag) ?: BrowserTag().also { webView.tag = it }
            val chosenCharset = charsetOverride ?: archive.rootCharset

            webView.settings.javaScriptEnabled = javaScriptEnabled
            webView.settings.domStorageEnabled = javaScriptEnabled
            if (tag.page?.document !== archive || tag.charset != chosenCharset || tag.scripts != javaScriptEnabled) {
                val page = tag.page?.takeIf { it.document === archive } ?: ReaderPage(archive)
                tag.page = page
                tag.charset = chosenCharset
                tag.scripts = javaScriptEnabled
                tag.search = ""
                tag.findStep = Int.MIN_VALUE
                webView.webViewClient = ArchiveClient(page, chosenCharset, onOpenLink)
                webView.loadUrl(page.localUrl)
            }

            if (tag.search != searchQuery) {
                tag.search = searchQuery
                if (searchQuery.isBlank()) webView.clearMatches() else webView.findAllAsync(searchQuery)
            }
            if (tag.findStep != findStep) {
                if (tag.findStep != Int.MIN_VALUE && searchQuery.isNotBlank()) webView.findNext(findForward)
                tag.findStep = findStep
            }
        },
        onRelease = { webView ->
            webView.stopLoading()
            webView.clearHistory()
            webView.destroy()
        }
    )
}

private class ArchiveClient(
    private val page: ReaderPage,
    private val charset: String,
    private val onOpenLink: (Uri) -> Unit
) : WebViewClient() {

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        return intercept(request.url.toString(), request.isForMainFrame)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        val url = uri.toString()
        val web = uri.scheme == "http" || uri.scheme == "https"
        when (uri.scheme) {
            "about", "data", "blob" -> return false
            "file", "content", "intent" -> return true
        }
        if (!request.isForMainFrame) return !web && uri.scheme != "cid"

        if (page.isLocal(url)) return false
        val base = page.document.rootUrl?.substringBefore('#')
        if ('#' in url && url.substringBefore('#') == base) {
            // A saved page's <base> also resolves fragment-only links against its source.
            view.loadUrl(page.localUrl + "#" + url.substringAfter('#'))
            return true
        }

        val archived = page.findPart(url)
        if (archived != null && archived.mimeType.equals("text/html", ignoreCase = true)) {
            page.loadPartAsDocument(view, archived, archived.contentLocation ?: url, archived.charsetName)
            return true
        }

        // Only a user click may launch a browser. Scripts and frames cannot
        // launch another app or hand off a file, content or intent URI.
        if (!uri.host.isNullOrBlank() && page.canOpenLink(url, request.hasGesture())) onOpenLink(uri)
        return true
    }

    private fun intercept(url: String, mainFrame: Boolean): WebResourceResponse? {
        if (mainFrame && page.isLocal(url)) {
            // WebView reads and closes the stream on its worker thread.
            val (encoding, input) = try {
                page.openRoot(charset)
            } catch (_: Exception) {
                return WebResourceResponse(
                    "text/plain", "UTF-8", 500, "Read error", emptyMap(),
                    ByteArrayInputStream("无法读取文件，请重新打开。".toByteArray())
                )
            }
            return WebResourceResponse(
                "text/html", encoding, 200, "OK", mapOf("Cache-Control" to "no-store"), input
            )
        }

        // Archived resources win. Returning null lets WebView handle missing
        // resources normally, including redirects, CORS and TLS checks.
        return page.findPart(url)?.let(::responseFor)
    }

    private fun responseFor(part: MhtmlParser.Part): WebResourceResponse {
        return if (part.mimeType == "text/html" || part.mimeType == "text/css") {
            val (text, _) = MhtmlParser.decodePartText(part)
            val normalized = if (part.mimeType == "text/html") {
                forceUtf8Html(text)
            } else {
                text.replace(Regex("^\\s*@charset\\s+[\"'][^\"']+[\"']\\s*;", RegexOption.IGNORE_CASE), "@charset \"UTF-8\";")
            }
            WebResourceResponse(
                part.mimeType,
                "UTF-8",
                ByteArrayInputStream(normalized.toByteArray(StandardCharsets.UTF_8))
            ).apply {
                // An archived iframe can also claim an arbitrary site's URL.
                if (part.mimeType == "text/html") {
                    responseHeaders = mapOf("Content-Security-Policy" to "sandbox allow-scripts allow-forms")
                }
            }
        } else {
            WebResourceResponse(
                part.mimeType.ifBlank { "application/octet-stream" },
                part.charsetName,
                ByteArrayInputStream(part.bytes)
            )
        }
    }
}

private fun ReaderPage.loadPartAsDocument(
    webView: WebView,
    part: MhtmlParser.Part,
    baseUrl: String?,
    charsetName: String?
) {
    val html = if (charsetName == null) {
        MhtmlParser.decodePartText(part).first
    } else {
        val charset = runCatching { Charset.forName(charsetName) }.getOrDefault(StandardCharsets.UTF_8)
        String(part.bytes, charset)
    }
    val utf8Html = forceUtf8Html(html, baseTag(html, baseUrl))

    // loadDataWithBaseURL expects the HTML string itself when baseUrl is HTTP(S).
    // The encoding argument is ignored in that mode, so passing Base64 here would
    // make WebView display encoded/plain text instead of rendering the document.
    webView.loadDataWithBaseURL(
        localUrl,
        utf8Html,
        "text/html",
        null,
        localUrl
    )
}
