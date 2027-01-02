package com.scythe.shared

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.concurrent.CancellationException

internal class SiteProvider(
    private val site: Site, private val browser: Browser,
    private val fetch: suspend (String) -> Document = { url ->
        val response = app.get(url, referer = site.root + "/", timeout = 12)
        Jsoup.parse(response.text, response.url)
    }
) : MainAPI() {
    override var mainUrl = site.root
    override var name = site.label
    override var lang = "en"
    override val usesWebView = true
    override val hasMainPage = true
    override val mainPage = mainPageOf(site.home to name)
    override val supportedTypes = setOf(TvType.Anime)

    private suspend fun page(url: String): Document? {
        if (!site.owns(url)) return null
        return try {
            fetch(url).takeIf { site.owns(it.location()) }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { null }
    }

    private suspend fun results(url: String, query: String? = null): List<SearchResponse> {
        fun parse(doc: Document?) = doc?.let(site::cards).orEmpty().filter {
            query == null || it.name.contains(query, true)
        }
        var cards = parse(page(url))
        if (cards.isEmpty()) cards = parse(browser.render(url, false))
        if (query != null && cards.isEmpty()) cards = parse(page(mainUrl + site.home))
        return cards.map { card ->
            newAnimeSearchResponse(card.name,card.url,TvType.Anime) { posterUrl = card.image }
        }
    }

    override suspend fun search(query: String) =
        if (query.isBlank()) emptyList() else results(site.search(query),query.trim())

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse =
        newHomePageResponse(name,if (page == 1) results(mainUrl + site.home) else emptyList(),false)

    override suspend fun load(url: String): LoadResponse? {
        if (!site.owns(url)) return null
        var doc = page(url)
        var links = doc?.let { site.episodes(it,url) }.orEmpty()
        if (links.isEmpty()) {
            doc = browser.render(url,true) ?: return null
            links = site.episodes(doc,url)
        }
        val detail = doc ?: return null
        val title = detail.selectFirst("h1")?.text()?.ifBlank { null }
            ?: detail.selectFirst("meta[property=og:title]")?.attr("content") ?: return null
        if (links.isEmpty() || Site.adult.containsMatchIn(title)) return null
        val rows = links.map { link ->
            newEpisode(url = link.url, fix = false, initializer = {
                episode = link.n
                name = "Episode " + link.n
            })
        }
        return newAnimeLoadResponse(title,url,TvType.Anime) {
            posterUrl = detail.selectFirst("meta[property=og:image]")?.absUrl("content")
            plot = detail.selectFirst("meta[property=og:description]")?.attr("content")
            addEpisodes(DubStatus.Subbed,rows)
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        if (!site.owns(data)) return false
        val doc = page(data)
        val media = mutableListOf<Media>()
        doc?.select("video[src],video source[src]")?.forEach { el ->
            el.absUrl("src").takeIf(streamUrl::matches)?.let { media.add(Media(it,data)) }
        }
        doc?.select("video track[src]")?.forEach { el ->
            val url = el.absUrl("src")
            if (url.startsWith("https://")) subtitleCallback(newSubtitleFile(
                el.attr("label").ifBlank { el.attr("srclang").ifBlank { "Subtitles" } },url))
        }
        var sent = false
        val players = doc?.select("iframe[src]")?.map { it.absUrl("src") }.orEmpty().toMutableList()
        if (site.host == "animex.one" && doc != null) {
            val ep = data.substringAfterLast("-episode-").toIntOrNull() ?: return false
            val id = data.substringBeforeLast("-episode-").substringAfterLast('-').toIntOrNull() ?: return false
            val pattern = Regex("""anilist_id:$id,[^{}]{0,250}?episode:$ep,player_url:"(https://flixcloud\.cc/e/[^"]+)"""")
            players.addAll(pattern.findAll(doc.data()).map { it.groupValues[1] })
        }
        if (media.isEmpty()) for (link in players.filter { it.startsWith("https://") }.distinct().take(4)) {
            try {
                loadExtractor(link,data,subtitleCallback) { sent = true; callback(it) }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { continue }
        }
        if (!sent && media.isEmpty()) media.addAll(browser.play(data))
        for (source in media.distinctBy { it.url }) {
            val type = when (source.url.substringBefore('?').substringAfterLast('.').lowercase()) {
                "m3u8" -> ExtractorLinkType.M3U8
                "mpd" -> ExtractorLinkType.DASH
                "mp4" -> ExtractorLinkType.VIDEO
                else -> continue
            }
            callback(newExtractorLink(name,name,source.url,type) {
                referer = source.ref
                headers = source.headers
            })
            sent = true
        }
        return sent
    }
}
