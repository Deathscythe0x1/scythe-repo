package com.fourkhdhub

import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class PlaybackTest {
    @Test fun failedUhdArchiveDoesNotPreventDirectFallback() = runBlocking {
        val mirrors = Jsoup.parse("""
            <title>Example 2160p</title>
            <a class="btn" href="https://example.org/invalid">TBox Server</a>
            <a id="pxl-1" href="https://pixeldrain.dev/u/fallback">Pixel</a>
        """)
        val resolver = Sources({ it }, { if (it == hub) download else mirrors }, {
            if ("invalid" in it) throw java.io.IOException()
            true
        })
        val results = mutableListOf<Stream>()
        assertTrue(resolver.load("2160|0|$hub") { results.add(it) })
        assertEquals("PixelServer", results.single().server)
    }

    private val hub = "https://hubcloud.mov/drive/example"
    private val page = "https://gamerxyt.com/hubcloud.php?id=example"
    private val download = Jsoup.parse("""<a id="download" href="$page">Download</a>""")
    private val servers = Jsoup.parse("""
        <title>Example.S01E03.1080p.mkv</title>
        <a id="pxl-1" href="https://pixeldrain.dev/u/unused">Pixel</a>
        <script>var pxl = "https://pixeldrain.dev/u/correct";</script>
        <a id="fsl" href="https://example.org/backup">FSL</a>
    """)

    @Test fun assignedPixelOverridesTheStaticPlaceholder() {
        assertEquals(page, Playback.serverPage(download))
        assertEquals(Stream("https://pixeldrain.dev/api/file/correct?download", 1080, "PixelServer"),
            Playback.streams(servers).first())
    }

    @Test fun boxRouteUsesTheDirectPixelAnchor() {
        val box = "https://hubcloud.mov/box/example?t=test"
        assertEquals(box, Playback.serverPage(Jsoup.parse("""<a id="download" href="$box">Get</a>""")))
        val doc = Jsoup.parse("""<title>Example 1080p</title><a id="pxl-1" href="https://pixeldrain.dev/u/boxfile">Pixel</a>""")
        assertEquals("https://pixeldrain.dev/api/file/boxfile?download", Playback.streams(doc).single().url)
    }

    @Test fun archivesAndErrorPagesAreNotStreams() {
        assertTrue(Playback.videoHeader(byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte())))
        assertTrue(Playback.videoHeader("0000ftyp".toByteArray()))
        assertFalse(Playback.videoHeader("PK\u0003\u0004".toByteArray()))
        assertFalse(Playback.videoHeader("<html>404".toByteArray()))
    }

    @Test fun hdKeepsAnIndependentBackupEvenWhenPixelPassesItsProbe() = runBlocking {
        val resolver = Sources({ it }, { if (it == hub) download else servers }, { true })
        val results = mutableListOf<Stream>()
        assertTrue(resolver.load("1080|0|$hub") { results.add(it) })
        assertEquals(listOf("PixelServer", "FSL"), results.map { it.server })
    }

    @Test fun cachedVersionOneLinkFallsBackToWorkingServer() = runBlocking {
        val resolver = Sources({ it }, { if (it == hub) download else servers }, { it.endsWith("/backup") })
        val results = mutableListOf<Stream>()
        assertTrue(resolver.load(hub) { results.add(it) })
        assertEquals("FSL", results.single().server)
    }

    @Test fun preferAvcAndRetryFailuresWithoutRepeatingSuccessfulResolutions() = runBlocking {
        val attempts = mutableListOf<String>()
        val resolver = Sources({ url ->
            attempts.add(url)
            if (url.endsWith("avc")) null else url
        }, { if (it == page) servers else download }, { true })
        val links = listOf("1080|1|$hub/hevc", "1080|0|$hub/avc", "1080|1|$hub/av1")
        assertTrue(resolver.load(links.joinToString("\n")) {})
        assertEquals(listOf("$hub/avc", "$hub/hevc"), attempts)
    }

    @Test fun unrelatedRedirectsAreIgnored() {
        assertNull(Source.parse("https://greenmotors.club.example.org/?id=123"))
        assertNull(Source.parse("https://hubcloud.mov.example.org/drive/test"))
    }
}
