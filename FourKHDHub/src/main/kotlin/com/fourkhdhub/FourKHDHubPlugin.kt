package com.fourkhdhub

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.CancellationException

@CloudstreamPlugin
class FourKHDHubPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(FourKHDHubProvider())
    }
}

class FourKHDHubProvider : MainAPI() {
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
        val doc = app.get(mainUrl + path).document
        return newHomePageResponse(request.name, listing(doc), doc.hasNext())
    }

    override suspend fun search(query: String) = search(query, 1).items

    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (query.isBlank()) return newSearchResponseList(emptyList(), false)
        val term = URLEncoder.encode(query.trim(), "UTF-8")
        val doc = app.get("$mainUrl/?s=$term&pagex=$page").document
        return newSearchResponseList(listing(doc), doc.hasNext())
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document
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
            val links = doc.select(".download-item").flatMap { Catalog.links(it) }.distinct()
            newMovieLoadResponse(title, url, TvType.Movie, links.joinToString("\n"))
        }
        response.posterUrl = doc.selectFirst("meta[property=og:image]")?.absUrl("content")
        response.plot = doc.selectFirst("p.mt-4")?.text()
        response.year = Catalog.year(doc.title())
        response.tags = doc.select(".badge-outline a").eachText().distinct()
        return response
    }

    private val hub = Regex("""^https://(?:www\.)?hubcloud\.[a-z.]+/(?:drive/|video/|hubcloud\.php\?).+""", RegexOption.IGNORE_CASE)

    private suspend fun destination(link: String): String? {
        if (hub.matches(link)) return link
        if (!link.startsWith("https://greenmotors.club/?id=")) return null
        // Let the site's timer finish. Follow only a HubCloud destination.
        val resolver = WebViewResolver(
            interceptUrl = hub, useOkhttp = false, timeout = 25_000L,
            script = """
                (function() {
                    if (window.fourKHubWaiting) return;
                    window.fourKHubWaiting = true;
                    const timer = setInterval(function() {
                        const a = document.querySelector('#btn_l a[href*="hubcloud."]');
                        if (a && /^(www\.)?hubcloud\./i.test(a.hostname) && a.protocol === 'https:') {
                            clearInterval(timer);
                            location.assign(a.href);
                        }
                    }, 500);
                })()
            """.trimIndent()
        )
        return resolver.resolveUsingWebView(link, "$mainUrl/").first?.url?.toString()
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit
    ): Boolean {
        val seen = Collections.synchronizedSet(mutableSetOf<String>())
        // The redirect page uses shared browser storage, so resolve one link at a time.
        for (link in data.lines().distinct()) {
            try {
                val target = destination(link) ?: continue
                loadExtractor(target, "$mainUrl/", subtitleCallback) { video ->
                    if (video.url.isNotBlank() && seen.add(video.url)) callback(video)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // An unavailable quality should not prevent trying the next one.
            }
        }
        return seen.isNotEmpty()
    }
}
