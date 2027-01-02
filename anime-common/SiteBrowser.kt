package com.scythe.shared

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.concurrent.ConcurrentHashMap

internal data class Media(val url: String, val ref: String, val headers: Map<String,String> = emptyMap())
internal val streamUrl = Regex("""(?i)https://[^/\s]+/[^\s?#]*\.(?:m3u8|mp4|mpd)(?:\?[^\s]*)?""")
internal interface Browser {
    suspend fun render(url: String, details: Boolean): Document?
    suspend fun play(url: String): List<Media>
}

internal class SiteBrowser(private val context: Context, private val site: Site) : Browser {
    private val mutex = Mutex()

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun <T> usePage(url: String, timeout: Long, task: suspend (WebView) -> T): T? {
        if (!site.owns(url)) return null
        return mutex.withLock {
            withContext(Dispatchers.Main) {
                val view = WebView(context)
                try {
                    view.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        mediaPlaybackRequiresUserGesture = false
                        javaScriptCanOpenWindowsAutomatically = false
                    }
                    view.measure(android.view.View.MeasureSpec.makeMeasureSpec(960,1073741824),
                        android.view.View.MeasureSpec.makeMeasureSpec(720,1073741824))
                    view.layout(0,0,960,720)
                    withTimeoutOrNull(timeout) { task(view) }
                } finally {
                    view.stopLoading()
                    view.destroy()
                }
            }
        }
    }

    private open inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.isForMainFrame && !site.owns(request.url.toString())
        override fun shouldOverrideUrlLoading(view: WebView, url: String) = !site.owns(url)
    }

    override suspend fun render(url: String, details: Boolean): Document? = usePage(url, 14000) { view ->
        view.webViewClient = Client()
        view.loadUrl(url)
        repeat(10) {
            delay(1100)
            val location = view.url?.takeIf(site::owns) ?: return@repeat
            val html = CompletableDeferred<String?>()
            view.evaluateJavascript("document.documentElement.outerHTML") { html.complete(it) }
            val raw = html.await() ?: return@repeat
            val doc = withContext(Dispatchers.Default) {
                val body = JSONTokener(raw).nextValue() as? String ?: return@withContext null
                Jsoup.parse(body, location)
            } ?: return@repeat
            if (if (details) site.episodes(doc, url).isNotEmpty() else site.cards(doc).isNotEmpty()) return@usePage doc
        }
        null
    }

    override suspend fun play(url: String): List<Media> = usePage(url, 21000) { view ->
        val found = ConcurrentHashMap<String,Media>()
        view.webViewClient = object : Client() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val link = request.url.toString()
                if (request.method == "GET" && streamUrl.matches(link) &&
                    !Regex("""(?i)/(ads?|previews?|trailers?)/""").containsMatchIn(link)) {
                    val headers = request.requestHeaders
                    found[link] = Media(link, headers["Referer"] ?: url,
                        headers.filterKeys { it.equals("Origin", true) || it.equals("User-Agent", true) })
                }
                return null
            }
        }
        view.loadUrl(url)
        repeat(35) {
            delay(500)
            if (found.isNotEmpty()) {
                delay(400)
                return@usePage found.values.sortedByDescending { it.url.contains("master", true) }.take(5)
            }
            if (site.owns(view.url.orEmpty())) view.evaluateJavascript("""
                (function(){
                    const v = document.querySelector('video');
                    if(v){ v.muted=true; v.play().catch(()=>{}); }
                    const play = document.querySelector('.vjs-big-play-button,.jw-icon-display,.plyr__control--overlaid');
                    if(play && !play.dataset.requested){play.dataset.requested='1';play.click();}
                })()
            """.trimIndent(),null)
        }
        emptyList()
    }.orEmpty()
}
