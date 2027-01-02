package com.animevilla

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvType
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class AnimeVillaTest {
    private val page = "$SITE/anime/sample/"
    private val watch = "https://avstream.org/sample/"
    private val group = "https://hsalinks.in/sample/"
    private val hub = "https://hubcloud.mov/drive/sample"
    private val server = "https://gamerxyt.com/hubcloud.php?id=sample"
    private fun card(url: String) = """
        <div><div class="kira-anime"><img src="/cover.jpg"/><span>Movie</span></div>
        <h2><a href="$url"><span data-en-title>Film</span><span data-nt-title>Other name</span></a></h2></div>
    """
    private fun post(label: String, type: String = "TV") = Jsoup.parse("""
        <h1><span data-en-title>Sample</span><span data-nt-title>Alt</span></h1>
        <ul class="anime-metadata"><li>$type</li></ul>
        <img class="attachment-featuredthumb" src="/cover.jpg">
        <div data-synopsis><h2>Sample</h2>Plot</div>
        <li class="list-none"><span>Aired:</span>May 1, 2024</li>
        <a href="$watch">Watch Now</a>
        <div class="download-section-item">
          <div class="download-section-item-res">$label</div>
          <a class="download-section-item-link" href="$group">HSA</a>
        </div>
    """, page)
    private fun player() = Jsoup.parse("""
        <script>window.ESP_DATA = {"episodes":[
          {"number":29,"key":"29","servers":[{"url":"https://playdrive.sbs/anime/embed/1/29"}]},
          {"number":27,"key":"27","servers":[{"url":"https://playdrive.sbs/anime/embed/1/27"}]}
        ]}; doNotEvaluate();</script>
    """, watch)

    @Test fun cardsUseOnlyTheCorrectDomainAndOneTitle() {
        val doc = Jsoup.parse(card(page) + card(page) + card("https://other.example/anime/test/") +
            """<a class="page-numbers" href="/genre/action/page/2/">2</a>""", SITE)
        assertEquals(Card("Film", page, "$SITE/cover.jpg", true), Catalog.cards(doc, "").single())
        assertTrue(Catalog.next(doc, 1))
        assertFalse(Catalog.next(doc, 2))
        assertEquals("$SITE/genre/action/page/2/", Catalog.page("genre/action", 2))
        assertEquals("$SITE/search/?s_keyword=A+%26+B", Catalog.searchUrl(" A & B "))
    }

    @Test fun seasonUsesAbsoluteNumbersAndRetainsPlayerOnlyEpisodes() = runBlocking {
        val provider = AnimeVillaProvider { url, _ ->
            if (url == watch) player() else post("S2 Episode 27-28 720p")
        }
        val result = provider.load(page) as AnimeLoadResponse
        assertEquals(2024, result.year)
        assertEquals("Plot", result.plot)
        val episodes = result.episodes.getValue(DubStatus.Dubbed)
        assertEquals(listOf(27, 28, 29), episodes.map { it.episode })
        assertTrue(episodes.all { it.season == 2 })
        val first = JSONObject(episodes.first().data)
        assertEquals(group, first.getJSONArray("groups").getJSONObject(0).getString("url"))
        val last = JSONObject(episodes.last().data)
        assertEquals(0, last.getJSONArray("groups").length())
        assertEquals("$watch?ep=29", last.getString("watch"))
    }

    @Test fun movieStillLoadsWhenTheEmbeddedPlayerIsUnavailable() = runBlocking {
        val provider = AnimeVillaProvider { url, _ ->
            if (url == watch) error("offline") else post("480p 720p 1080p Links", "Movie")
        }
        val movie = provider.load(page) as MovieLoadResponse
        assertEquals(TvType.AnimeMovie, movie.type)
        assertEquals(1, JSONObject(movie.dataUrl).getJSONArray("groups").length())
    }

    @Test fun singleEpisodesAndPacksNeverMatchUnrelatedNumbers() {
        val doc = Jsoup.parse("""
            <div class=card-body><h5>Episode 1-10 ZIP</h5><a href="$hub">Pack</a></div>
            <div class=card-body><h5>Episode 11</h5><a href="$hub-11">Play</a></div>
            <div class=card-body><h5>Episode 11</h5><a href="https://ads.example/">Ad</a></div>
        """)
        assertEquals(Hub(hub, 720, true), Mirrors.hubs(doc, 3, "720p").single())
        assertEquals(Hub("$hub-11", 1080, false), Mirrors.hubs(doc, 11, "1080p").single())
        assertTrue(Mirrors.hubs(doc, 12, "").isEmpty())
        assertEquals(Part(2, 9), "S02E09 - Show".part(1))
        assertNull("Episode 1-12".part(1))
    }

    @Test fun useVerifiedPixelMirrorBeforeOpeningAnyArchive() = runBlocking {
        val expected = "https://pixeldrain.dev/api/file/real?download"
        val resolver = Resolver({ url, _ ->
            when (url) {
                group -> Jsoup.parse("""<div class=card-body><h5>Episode 1</h5><a href="$hub">HD</a></div>""")
                hub -> Jsoup.parse("""<a href="$server">View links</a>""")
                server -> Jsoup.parse("""
                    <title>S1E01 - 1080p</title>
                    <a id="pxl-1" href="https://pixeldrain.dev/u/unused">Download</a>
                    <script>var pxl = "https://pixeldrain.dev/u/real";</script>
                    <a class=btn href="https://hubcloud.mov/drive/zd/sample">TBOX Server</a>
                """)
                else -> throw AssertionError("Unexpected archive request")
            }
        }, { it == expected })
        val data = JSONObject("""{"page":"$page","episode":1,"groups":[{"url":"$group"}]}""")
        assertEquals(Mirror(expected, 1080, "PixelServer", false), resolver.resolve(data, false).single())
    }

    @Test fun boxLinksMustBeReadyAndHaveAnApprovedHost() {
        fun box(state: String, url: String) = Jsoup.parse("""
            <script>var T = "value", S = {"state":"$state","link":"$url"};</script>
        """)
        val url = "https://files.example.workers.dev/test.zip"
        assertEquals(url, Mirrors.readyBox(box("ready", url)))
        assertNull(Mirrors.readyBox(box("working", url)))
        assertNull(Mirrors.readyBox(box("ready", "https://files.example.workers.dev.bad.example/test.zip")))
    }
}
