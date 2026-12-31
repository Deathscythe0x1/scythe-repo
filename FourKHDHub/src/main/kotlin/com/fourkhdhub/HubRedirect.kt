package com.fourkhdhub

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

internal class HubRedirect(private val context: Context) {
    // These redirects share origin storage even across separate WebViews.
    private val lock = Mutex()

    suspend fun resolve(url: String): String? {
        if (Playback.isHub(url)) return url
        if (!Playback.isRedirect(url)) return null
        return lock.withLock {
            withContext(Dispatchers.Main) { withTimeoutOrNull(32_000) { follow(url) } }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun follow(url: String): String {
        val view = WebView(context)
        try {
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkImage = true
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView, request: WebResourceRequest
                ): WebResourceResponse? {
                    val uri = request.url
                    if (uri.scheme == "https" && uri.host in setOf("greenmotors.club", "greenmotors.cc")) {
                        return null
                    }
                    return WebResourceResponse("text/plain", "UTF-8", null)
                }
            }
            view.loadUrl(url)
            while (true) {
                delay(500)
                val result = CompletableDeferred<String?>()
                view.evaluateJavascript(NEXT_LINK) { result.complete(it) }
                val target = result.await()?.trim('"') ?: continue
                if (Playback.isHub(target)) return target
            }
        } finally {
            view.stopLoading()
            view.destroy()
        }
    }

    private companion object {
        // Continue starts the site's countdown. Read the final anchor without opening a popup.
        const val NEXT_LINK = """
            (function() {
                if (location.hostname !== 'greenmotors.cc' && location.hostname !== 'greenmotors.club') return;
                const link = document.querySelector('#btn_l a[href*="hubcloud."]');
                if (link) return link.href;
                const next = document.querySelector('#btn_l #verify_btn:not(.disabled)');
                if (next && /^click to continue$/i.test(next.textContent.trim()) && !next.dataset.started) {
                    next.dataset.started = '1';
                    next.click();
                }
            })()
        """
    }
}
