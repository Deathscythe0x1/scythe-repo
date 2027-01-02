package com.katworld

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PikaTest {
    private val base = "https://new.pikahd.co"
    private val pack = "$base/season.zip"
    private val direct = "https://cdn.example.com/movie.mp4"
    private fun video(seed: Int) = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()) +
        ByteArray(100000) { (it + seed).toByte() }

    private fun archive(vararg files: Pair<String, ByteArray>): PikaArchive {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in files) {
                zip.putNextEntry(ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = data.size.toLong()
                    crc = CRC32().apply { update(data) }.value
                })
                zip.write(data)
                zip.closeEntry()
            }
        }
        val bytes = out.toByteArray()
        return PikaArchive.parse(bytes.size.toLong()) { start, length ->
            bytes.copyOfRange(start.toInt(), start.toInt() + length)
        }
    }

    private val season by lazy { archive("Show.S02E02.mkv" to video(2),
        "Season 2/01.mkv" to video(1), "Show.S01E02.mkv" to video(3),
        "info.txt" to byteArrayOf(1, 2)) }

    @Test fun matchesSeasonAndNumberWithoutUsingZipOrder() {
        assertEquals(setOf(Part(2, 2), Part(2, 1), Part(1, 2)), season.parts(2).toSet())
        assertArrayEquals(video(2).copyOfRange(32760, 32800),
            season.open(Part(2, 2), true)!!.slice(32760, 40))
        assertNull(season.open(Part(2, 3), true))
        assertNull(season.open(null, false))
        assertNull(archive("wrong.mkv" to ByteArray(400)).open(null, false))
        val single = archive("unnumbered.mkv" to video(1))
        assertNull(single.open(Part(2, 3), true))
        assertNotNull(single.open(Part(2, 3), false))
    }

    @Test fun loopbackSupportsSeekingAndRejectsInvalidRanges() {
        val url = URL(PikaStream.serve(season.open(Part(1, 2), true)!!)!!)
        assertEquals("127.0.0.1", url.host)
        for ((range, status) in listOf("32761-32910" to 206, "999999-" to 416)) {
            val c = url.openConnection() as HttpURLConnection
            c.setRequestProperty("Range", "bytes=$range")
            try {
                assertEquals(status, c.responseCode)
                if (status == 206) assertArrayEquals(video(3).copyOfRange(32761, 32911),
                    c.inputStream.use { it.readBytes() })
            } finally { c.disconnect() }
        }
    }

    private val requests = mutableListOf<String>()
    private fun api(body: String, player: String = "") = object : KatWorldBaseProvider(Site.PIKA,
        { url, _ ->
            when (url) {
                "https://katworld.net/?type=PikaHD" -> Reply(302, "$base/")
                "$base/" -> Reply(200, body = """<article><a href="/show">Show</a></article>""")
                "$base/show" -> Reply(200, body = "<article><h1>Show Season 2</h1>$body</article>")
                "https://links.kmhd.me/play?id=show" -> Reply(200, body = player)
                else -> throw AssertionError("Unexpected request $url")
            }
        },
        { url, _, _, emit ->
            requests.add(url)
            if (url.endsWith("good")) emit(newExtractorLink("Test", "Test", direct, ExtractorLinkType.VIDEO))
            url.endsWith("good")
        },
        { link, _ -> requests.add(link); season }
    ) {}

    @Test fun mirrorFirstForEachEpisodeAndOnlyMissingEpisodeUsesZip() = runBlocking {
        val provider = api("""
            <a href="$pack">Season Pack</a>
            <iframe src="https://links.kmhd.meplay?id=show"></iframe>
        """, """
            <script>app.resolve({id:1,data:{info:{
              b:{name:"Show_S02E02.mkv"},a:{name:"Show_S02E01.mkv",streamtape_res:"bad",streamwish_res:"good"}
            }}})</script>
            <script>app.resolve({id:2,data:{streamtape_res:{link:"https://streamtape.com/e/"},
              streamwish_res:{link:"https://hglink.to/e/"}}})</script>
        """)
        val show = provider.load("$base/show") as AnimeLoadResponse
        val episodes = show.episodes.values.single()
        assertEquals(listOf(1, 2), episodes.map { it.episode })
        assertTrue(requests.isEmpty())
        val results = mutableListOf<String>()
        assertTrue(provider.loadLinks(episodes[0].data, false, {}) { results.add(it.url) })
        assertEquals(listOf("https://streamtape.com/e/bad", "https://hglink.to/e/good"), requests)
        assertEquals(listOf(direct), results)
        assertFalse(provider.loadLinks(episodes[1].data, true, {}) { fail() })
        assertFalse(pack in requests)
        assertTrue(provider.loadLinks(episodes[1].data, false, {}) { results.add(it.url) })
        assertEquals(1, requests.count { it == pack })
        assertArrayEquals(video(2), URL(results.last()).openStream().use { it.readBytes() })
    }

    @Test fun zipOnlySeasonUsesTheIndexAndNeverEmitsTheZipUrl() = runBlocking {
        val provider = api("""<a href="$pack">Download ZIP</a>""")
        val show = provider.load("$base/show") as AnimeLoadResponse
        val episodes = show.episodes.values.single()
        assertEquals(listOf(1 to 2, 2 to 1, 2 to 2), episodes.map { it.season to it.episode })
        assertEquals(listOf(pack), requests)
        assertTrue(provider.loadLinks(episodes[1].data, false, {}) { assertTrue(it.url.startsWith("http://127.0.0.1:")) })
    }

    @Test fun failedMirrorOpensOnlyTheCorrectMemberOfALabelledPack() = runBlocking {
        val provider = api("""
            <a href="https://streamtape.com/e/bad">Episode 2</a>
            <a href="https://streamtape.com/e/good">Episode 3</a>
            <a href="/files?id=pack">Season 2 ZIP</a>
        """)
        val episodes = (provider.load("$base/show") as AnimeLoadResponse).episodes.values.single()
        assertEquals(listOf(2, 3), episodes.map { it.episode })
        assertTrue(provider.loadLinks(episodes[1].data, false, {}) { assertEquals(direct, it.url) })
        assertEquals(listOf("https://streamtape.com/e/good"), requests)
        assertTrue(provider.loadLinks(episodes[0].data, false, {}) {
            assertArrayEquals(video(2), URL(it.url).openStream().use { input -> input.readBytes() })
        })
        assertEquals(listOf("https://streamtape.com/e/bad", "$base/files?id=pack"), requests.takeLast(2))
    }

    @Test fun compressedArchivesAreNeverHandedToThePlayer() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("Show.S02E01.mkv"))
            zip.write(video(1))
            zip.closeEntry()
        }
        val bytes = out.toByteArray()
        val compressed = PikaArchive.parse(bytes.size.toLong()) { start, length ->
            bytes.copyOfRange(start.toInt(), start.toInt() + length)
        }
        assertTrue(compressed.parts(2).isEmpty())
        assertNull(compressed.open(Part(2, 1), true))
    }
}
