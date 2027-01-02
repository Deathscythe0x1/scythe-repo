package com.animevilla

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import android.content.Context
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

@CloudstreamPlugin
class AnimeVillaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnimeVillaProvider(HubRedirect(context.applicationContext)::resolve))
    }
}

private suspend fun fetchPage(url: String, ref: String): org.jsoup.nodes.Document {
    val response = app.get(url, referer = ref, timeout = 12)
    return Jsoup.parse(response.text, response.url)
}

internal class AnimeVillaProvider(
    private val redirect: suspend (String) -> String? = { it.takeIf(Playback::isHub) },
    private val fetch: Fetch = ::fetchPage
) : MainAPI() {
    override var mainUrl = SITE
    override var name = "AnimeVilla"
    override var lang = "hi"
    override val hasMainPage = true
    override val usesWebView = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val mainPage = mainPageOf(*Catalog.rows.toTypedArray())
    private val slots = Semaphore(3)
    private val resolver = Resolver(fetch)

    private fun Card.result(): SearchResponse = if (movie) {
        newMovieSearchResponse(title, url, TvType.AnimeMovie) { posterUrl = poster }
    } else newAnimeSearchResponse(title, url, TvType.Anime) {
        posterUrl = poster
        addDubStatus(DubStatus.Dubbed)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val number = page.coerceAtLeast(1)
        val url = Catalog.page(request.data, number)
        val doc = slots.withPermit { fetch(url, "$SITE/") }
        val cards = Catalog.cards(doc, request.data).map { it.result() }
        return newHomePageResponse(request.name, cards, cards.isNotEmpty() && Catalog.next(doc, number))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        return Catalog.cards(fetch(Catalog.searchUrl(query), "$SITE/"), "search").map { it.result() }
    }

    override suspend fun load(url: String): LoadResponse? {
        if (!url.startsWith("$SITE/anime/")) return null
        val show = Catalog.show(fetch(url, "$SITE/")) ?: return null
        val rows = show.watch?.let { optional { Catalog.episodes(fetch(it, url)) } }.orEmpty()
        fun payload(number: Int?, season: Int, row: EpisodeRow?): String {
            val groups = show.groups.filter { number == null || it.range == null || number in it.range }
            val data = JSONObject().put("page", url).put("season", season).put("title", show.title)
            if (number != null) data.put("episode", number)
            data.put("groups", JSONArray().apply {
                groups.forEach { put(JSONObject().put("url", it.url).put("label", it.label)) }
            })
            if (show.watch != null) {
                val key = URLEncoder.encode(row?.key ?: (number ?: 1).toString(), "UTF-8")
                data.put("watch", show.watch.substringBefore('?') + "?ep=$key")
            }
            data.put("servers", JSONArray(row?.servers.orEmpty()))
            return data.toString()
        }
        val result = if (show.movie) {
            newMovieLoadResponse(show.title, url, TvType.AnimeMovie, payload(null, 1, rows.firstOrNull()))
        } else {
            val byNumber = rows.associateBy { it.number }
            val numbers = byNumber.keys.toSortedSet()
            show.groups.forEach { it.range?.let { range -> numbers.addAll(range) } }
            val episodes = numbers.map { number ->
                val seasonNumber = show.groups.firstOrNull { it.range?.contains(number) == true }?.season ?: show.season
                newEpisode(url = payload(number, seasonNumber, byNumber[number]), fix = false, initializer = {
                    name = "Episode $number"
                    season = seasonNumber
                    episode = number
                })
            }
            newAnimeLoadResponse(show.title, url, TvType.Anime) {
                addEpisodes(DubStatus.Dubbed, episodes)
            }
        }
        result.posterUrl = show.poster
        result.plot = show.synopsis
        result.tags = show.tags
        result.year = show.year
        return result
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit
    ): Boolean {
        val item = runCatching { JSONObject(data) }.getOrNull() ?: return false
        var mirrors = resolver.resolve(item, isCasting)
        if (mirrors.isEmpty()) {
            if (watch(item, subtitleCallback, callback)) return true
            mirrors = optional { Backup(fetch, redirect, resolver).resolve(item, isCasting) }.orEmpty()
        }
        for (mirror in mirrors) {
            callback(newExtractorLink(name, "$name • ${mirror.name}", mirror.url, ExtractorLinkType.VIDEO) {
                quality = mirror.quality
            })
        }
        return mirrors.isNotEmpty()
    }

    private suspend fun watch(
        item: JSONObject, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit
    ): Boolean {
        val watch = item.optString("watch").takeIf { it.onHost("avstream.org") } ?: return false
        val servers = item.optJSONArray("servers") ?: return false
        var emitted = false
        val media = Regex("""(?i)^https://[^ ]+\.(?:m3u8|mp4|mpd)(?:\?.*)?$""")
        for (i in 0 until servers.length()) {
            val server = servers.optString(i)
            if (media.matches(server)) {
                callback(newExtractorLink(name, "$name • AV Stream", server, videoType(server)) { referer = watch })
                emitted = true
            } else if (!server.onHost("playdrive.sbs")) {
                optional { loadExtractor(server, watch, subtitleCallback) { emitted = true; callback(it) } }
            }
        }
        if (emitted) return true
        // Open the actual episode page and use only a media request made by its player.
        val request = optional {
            kotlinx.coroutines.withTimeoutOrNull(9000L) {
                WebViewResolver(interceptUrl = media, useOkhttp = false, userAgent = null, timeout = 8000L)
                    .resolveUsingWebView(watch, "$SITE/").first
            }
        } ?: return false
        val source = request.url.toString()
        if (!media.matches(source)) return false
        callback(newExtractorLink(name, "$name • AV Stream", source, videoType(source)) {
            referer = request.header("Referer") ?: watch
            headers = listOf("Origin", "User-Agent").mapNotNull { key ->
                request.header(key)?.let { key to it }
            }.toMap()
        })
        return true
    }

    private fun videoType(url: String) = when (url.substringBefore('?').substringAfterLast('.').lowercase()) {
        "m3u8" -> ExtractorLinkType.M3U8
        "mpd" -> ExtractorLinkType.DASH
        else -> ExtractorLinkType.VIDEO
    }
}
