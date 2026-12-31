package com.fourkhdhub

import com.lagradost.cloudstream3.*
import android.content.Context
import android.util.Log
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder

@CloudstreamPlugin
class FourKHDHubPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(FourKHDHubProvider(context.applicationContext))
    }
}

class FourKHDHubProvider(context: Context) : MainAPI() {
    override val usesWebView = true
    private val sources = Sources(
        redirect = HubRedirect(context)::resolve,
        // Fetch the host's HTML including its inline PixelServer assignment.
        fetch = { Jsoup.connect(it).timeout(12_000).get() },
        report = { Log.d("FourKHDHub", it) }
    )

    private suspend fun fetchPage(url: String): Document {
        val response = app.get(url, timeout = 12)
        return Catalog.parsePage(response.text, response.url)
    }
    override var mainUrl = "https://4khdhub.lol"
    override var name = "4KHDHub"
    override var lang = "hi"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true
    override val mainPage = mainPageOf(
        "" to "Latest",
        "movies" to "Movies",
        "series" to "TV Series"
    )

    private fun listing(doc: Document) = Catalog.cards(doc).map { card ->
        if ("-series-" in card.url) {
            newTvSeriesSearchResponse(card.title, card.url, TvType.TvSeries) {
                posterUrl = card.poster
                year = card.year
            }
        } else {
            newMovieSearchResponse(card.title, card.url, TvType.Movie) {
                posterUrl = card.poster
                year = card.year
            }
        }
    }

    private fun Document.hasNext() = selectFirst("link[rel=next]") != null

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val category = request.data
        val path = if (category.isBlank()) "/?pagex=$page"
            else "/category/$category/?catx=$category&pagex=$page"
        val doc = fetchPage(mainUrl + path)
        return newHomePageResponse(request.name, listing(doc), doc.hasNext())
    }

    override suspend fun search(query: String) = search(query, 1).items

    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (query.isBlank()) return newSearchResponseList(emptyList(), false)
        val term = URLEncoder.encode(query.trim(), "UTF-8")
        val doc = fetchPage("$mainUrl/?s=$term&pagex=$page")
        return newSearchResponseList(listing(doc), doc.hasNext())
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = fetchPage(url)
        val title = doc.selectFirst("h1.page-title")?.text()
            ?.replace(Regex("""\s*\(\d{4}\)$"""), "") ?: return null
        val response = if ("-series-" in url || doc.selectFirst(".episode-item") != null) {
            val episodes = Catalog.episodes(doc).map { (key, links) ->
                newEpisode(url = links.joinToString("\n"), fix = false, initializer = {
                    season = key.season
                    episode = key.episode
                })
            }
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes)
        } else {
            val links = Catalog.movieLinks(doc)
            newMovieLoadResponse(title, url, TvType.Movie, links.joinToString("\n"))
        }
        response.posterUrl = doc.selectFirst("meta[property=og:image]")?.absUrl("content")
        response.plot = doc.selectFirst("p.mt-4")?.text()
        response.year = Catalog.year(doc.title())
        response.tags = doc.select(".badge-outline a").eachText().distinct()
        return response
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit
    ): Boolean = sources.load(data) { stream ->
        callback(newExtractorLink(name, "$name • ${stream.server}", stream.url, ExtractorLinkType.VIDEO) {
            quality = stream.quality
        })
    }
}
