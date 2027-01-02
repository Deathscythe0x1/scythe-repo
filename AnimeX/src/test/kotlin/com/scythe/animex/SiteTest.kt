package com.scythe.animex

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import com.lagradost.cloudstream3.AnimeLoadResponse

class SiteTest {
    private val site = Site("AnimeX","animex.one","/home","/catalog?search=")
    private val root = site.root
    private val noBrowser = object: Browser {
        override suspend fun render(url:String, details:Boolean) = error("Unexpected render")
        override suspend fun play(url:String) = error("Unexpected player")
    }
    @Test fun rejectForeignHostsAndDuplicates() {
        assertFalse(site.owns("https://animex.one.evil.invalid/anime/test-1"))
        assertFalse(site.owns("https://other.org@animex.one/"))
        assertFalse(site.owns("http://animex.one/"))
        val doc = Jsoup.parse("""
            <a href="/anime/series-25"><img alt="Series" src="/poster.jpg"></a>
            <a href="/anime/series-25">Series</a>
            <a href="/anime/other-29">Hentai</a>
            <a href="https://invalid.example/anime/x">Wrong</a>
        """,root)
        assertEquals(listOf(Card("Series","$root/anime/series-25","$root/poster.jpg")),site.cards(doc))
    }

    @Test fun fullFlowWithMediaFixture() = runBlocking {
        val api = SiteProvider(site,noBrowser) { url ->
            Jsoup.parse(when(url) {
                "$root/catalog?search=Show" -> """<a href="/anime/show-456">Show</a>"""
                "$root/anime/show-456" -> "<h1>Show</h1><script>var show={episodeCount:12}</script>"
                "$root/watch/show-456-episode-12" -> """<video><source src="https://media.example/video.m3u8?token=x"></video>"""
                else -> error(url)
            },url)
        }
        val rows = (api.load(api.search("Show").single().url) as AnimeLoadResponse).episodes.values.single()
        assertEquals(12,rows.size)
        val links = mutableListOf<String>()
        assertTrue(api.loadLinks(rows.last().data,false,{}) { links.add(it.url) })
        assertEquals(listOf("https://media.example/video.m3u8?token=x"),links)
        assertFalse(api.loadLinks("https://invalid.example",false,{},{ }))
    }
}
