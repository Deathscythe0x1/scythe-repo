package com.katworld

import com.lagradost.cloudstream3.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class KatMovie18Test {
    private val portal = "https://katworld.net/?type=Katmovie18"
    private val root = "https://next.katmovie18.my"
    private val home = """
        <script>app.resolve({id:1,data:{success:true,data:{items:[
            {slug:"test-film",post_title:"Test Film (2024)",post_status:"publish"},
            {slug:"test-show",post_title:"Test Show",categories:["series"]}
        ],page:1,totalPages:2}},error:void 0})</script>
        <script>app.resolve({id:2,data:{success:true,data:[{slug:"series"}]}})</script>
    """.trimIndent()

    @Test fun onlyTheAdultProviderUsesNsfw() {
        val provider = KatMovie18Provider()
        assertEquals("Katmovie18", provider.name)
        assertEquals(setOf(TvType.NSFW), provider.supportedTypes)
        for (other in listOf(PikaHDProvider(), KatMovieHDProvider(), KatDramaProvider(),
            MoviesBabaProvider(), KatMovie4KProvider())) {
            assertFalse(TvType.NSFW in other.supportedTypes)
        }
        assertFalse(Site.ADULT.accepts("katmovie18.my.example.com"))
        assertFalse(Site.ADULT.accepts("katmoviehd.org"))
    }

    @Test fun portalDiscoveryCategoriesSearchAndPagination() = runBlocking {
        val calls = mutableListOf<String>()
        val api = object : KatWorldBaseProvider(Site.ADULT, { url, _ ->
            calls.add(url)
            when (url) {
                portal -> Reply(302, "$root/")
                "$root/", "$root/category/series", "$root/?q=test+film" -> Reply(200, body = home)
                "$root/?page=2" -> Reply(200, body = home.replace("page:1", "page:2"))
                else -> error("Unexpected URL: $url")
            }
        }) {}
        val first = api.getMainPage(1, MainPageRequest("Latest Releases", "", false))
        assertTrue(first.hasNext)
        val cards = first.items.single().list
        assertEquals(2, cards.size)
        assertTrue(cards.first() is MovieSearchResponse)
        assertTrue(cards.last() is TvSeriesSearchResponse)
        assertTrue(cards.all { it.type == TvType.NSFW })
        assertEquals("$root/test-film", cards.first().url)
        assertEquals(2, api.getMainPage(1, MainPageRequest("Series", "series", false)).items.single().list.size)
        assertEquals(2, api.search("test film").size)
        assertFalse(api.getMainPage(2, MainPageRequest("Latest Releases", "", false)).hasNext)
        assertEquals(listOf(portal, "$root/", "$root/category/series", "$root/?q=test+film", "$root/?page=2"), calls)
    }

    @Test fun moviesAndEpisodesKeepTheirOwnPlayers() = runBlocking {
        val links = mutableListOf<String>()
        val watch = "https://links.kmhd.me/play?id=example"
        val api = object : KatWorldBaseProvider(Site.ADULT, { url, _ ->
            when (url) {
                portal -> Reply(302, "$root/")
                "$root/" -> Reply(200, body = home)
                "$root/test-film" -> Reply(200, body = """
                    <article><h1>Test Film</h1><iframe src="$watch"></iframe></article>
                """)
                watch -> Reply(200, body = """
                    <script>app.resolve({id:1,data:{info:{a:{name:"Test.mkv",streamtape_res:"film"}}}})</script>
                    <script>app.resolve({id:2,data:{streamtape_res:{link:"https://streamtape.com/e/"}}})</script>
                """)
                "$root/test-show" -> Reply(200, body = """
                    <article><h1>Test Show S01</h1>
                    <a href="https://streamtape.com/e/one">Episode 1</a>
                    <a href="https://streamtape.com/e/two">Episode 2</a></article>
                """)
                else -> error("Unexpected URL: $url")
            }
        }, { url, _, _, _ ->
            // Record the handoff to CloudStream without contacting an external host.
            links.add(url)
            false
        }) {}
        val film = api.load("$root/test-film") as MovieLoadResponse
        val show = api.load("$root/test-show") as TvSeriesLoadResponse
        assertEquals(TvType.NSFW, film.type)
        assertEquals(TvType.NSFW, show.type)
        assertEquals(listOf(1, 2), show.episodes.map { it.episode })
        for (data in listOf(film.dataUrl) + show.episodes.map { it.data }) {
            api.loadLinks(data, false, {}, {})
        }
        assertEquals(listOf("film", "one", "two").map { "https://streamtape.com/e/$it" }, links)
    }

    @Test fun standardProvidersIgnoreAdultWrapperLinks() = runBlocking {
        val api = object : KatWorldBaseProvider(Site.HD,
            { _, _ -> throw AssertionError("Unexpected wrapper fetch") },
            { _, _, _, _ -> throw AssertionError("Unexpected extractor call") }
        ) {}
        assertFalse(api.loadLinks("$root/play", false, {}, {}))
    }
}
