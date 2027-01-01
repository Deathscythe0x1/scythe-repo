package com.fourkhdhub

import org.jsoup.nodes.Document
import java.net.HttpURLConnection
import java.net.URL

internal data class Stream(val url: String, val quality: Int, val server: String)

internal object Playback {
    private val hub = Regex("""https://(?:www\.)?hubcloud\.[a-z]+/(?:drive/|video/|box/|hubcloud\.php\?).+""")
    private val redirect = Regex("""https://greenmotors\.(?:club|cc)/\?id=.+""")
    private val pixel = Regex("""https://(pixeldrain\.[a-z]+)/u/([A-Za-z0-9_-]+)/?""")
    private val assignedPixel = Regex("""\b(?:var|let|const)\s+pxl\s*=\s*["']([^"']+)["']""")
    private val resolution = Regex("""(?i)(\d{3,4})p""")

    fun isHub(url: String) = hub.matches(url)
    fun isRedirect(url: String) = redirect.matches(url)

    fun serverPage(doc: Document): String? =
        doc.selectFirst("a#download[href]")?.absUrl("href")?.takeIf {
            it.startsWith("https://gamerxyt.com/hubcloud.php?") || isHub(it)
        }

    fun streams(doc: Document): List<Stream> {
        val quality = resolution.find(doc.title())?.groupValues?.get(1)?.toIntOrNull() ?: 0
        // The static PixelServer href can be a placeholder. Read the URL the page assigns.
        val assigned = doc.select("script").firstNotNullOfOrNull {
            assignedPixel.find(it.data())?.groupValues?.get(1)
        }
        val link = assigned ?: doc.selectFirst("a[id^=pxl-]")?.absUrl("href")
        val parts = link?.let { pixel.matchEntire(it) }?.groupValues
        return buildList {
            if (parts != null) {
                add(Stream("https://${parts[1]}/api/file/${parts[2]}?download", quality, "PixelServer"))
            }
            doc.select("a#fsl[href], a.btn:contains(TBOX Server)").forEach {
                val url = it.absUrl("href").replace(" ", "%20").replace("#", "%23")
                if (url.startsWith("https://") && !isHub(url)) {
                    add(Stream(url, quality, if (it.id() == "fsl") "FSL" else "TBox"))
                }
            }
        }.distinctBy { it.url }
    }

    fun videoHeader(bytes: ByteArray): Boolean =
        bytes.take(4) == listOf<Byte>(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()) ||
            (bytes.size >= 8 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp")

    // Some mirrors return ZIP archives or error pages even with HTTP 200.
    fun playable(url: String): Boolean {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 6000
            connection.readTimeout = 6000
            connection.setRequestProperty("Range", "bytes=0-31")
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (connection.responseCode != 206 ||
                !connection.getHeaderField("Content-Range").orEmpty().startsWith("bytes 0-31/")) return false
            connection.inputStream.use { input ->
                val bytes = ByteArray(8)
                java.io.DataInputStream(input).readFully(bytes)
                videoHeader(bytes)
            }
        } catch (_: java.io.IOException) {
            false
        } finally {
            connection.disconnect()
        }
    }
}
