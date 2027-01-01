package com.fourkhdhub

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import org.jsoup.Jsoup

internal const val HD_PLAY = "https://hdplay4u.net/"

internal suspend fun MainAPI.hdListing(page: Int, heading: String, type: String): HomePageResponse {
    val response = app.get(HD_PLAY + "api/search.php?q=&type=$type&per_page=12&page=$page", referer = HD_PLAY)
    val result = JSONObject(response.text)
    val items = result.getJSONArray("items")
    val cards = (0 until items.length()).mapNotNull { index ->
        val item = items.getJSONObject(index)
        val path = item.optString("watch")
        val title = item.optString("title")
        val poster = item.optString("poster_url")
        val url = HD_PLAY + path.removePrefix("/")
        when {
            path.startsWith("/series/") -> newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                posterUrl = poster
            }
            path.startsWith("/watch/") -> newMovieSearchResponse(title, url, TvType.Movie) {
                posterUrl = poster
            }
            else -> null
        }
    }
    return newHomePageResponse(heading, cards, page < result.optInt("pages"))
}

internal suspend fun MainAPI.hdDetails(url: String): LoadResponse? {
    suspend fun fetch(page: String) = Jsoup.parse(app.get(page, referer = HD_PLAY).text, page)
    val doc = fetch(url)
    val payload = doc.select("script").map { it.data() }
        .firstOrNull { "window.__PA_PLAY__ =" in it } ?: return null
    val item = JSONObject(payload.substringAfter("window.__PA_PLAY__ =").trimStart()).getJSONObject("item")
    val response = if (url.startsWith(HD_PLAY + "series/")) {
        val current = item.optInt("season")
        val seasons = doc.select("#seasonChips a[data-season]").associate {
            it.attr("data-season").toInt() to it.absUrl("href")
        }
        val episodes = seasons.toSortedMap().flatMap { (number, first) ->
            val seasonPage = if (number == current) doc else fetch(first)
            seasonPage.select("a.ep[data-ep][href]").mapNotNull { entry ->
                val link = entry.absUrl("href")
                if (!link.startsWith(HD_PLAY + "series/")) return@mapNotNull null
                newEpisode(url = link, fix = false, initializer = {
                    season = number
                    episode = entry.attr("data-ep").toInt()
                    name = entry.select("h3").first()?.ownText()
                    description = entry.select("p").text()
                })
            }
        }
        newTvSeriesLoadResponse(item.getString("show_title"), url, TvType.TvSeries, episodes)
    } else {
        newMovieLoadResponse(item.getString("title"), url, TvType.Movie, url)
    }
    response.posterUrl = item.optString("poster")
    response.plot = item.optString("overview")
    response.year = Catalog.year(item.optString("release_date"))
    return response
}

internal suspend fun hdPlayback(url: String, callback: (ExtractorLink) -> Unit): Boolean {
    // Use only media requested by the public player itself.
    val resolver = WebViewResolver(
        interceptUrl = Regex("""^https://[^ ]+\.m3u8(?:\?.*)?$""", RegexOption.IGNORE_CASE),
        useOkhttp = false, userAgent = null, timeout = 20_000L
    )
    val request = resolver.resolveUsingWebView(url, HD_PLAY).first ?: return false
    callback(newExtractorLink("HDPlay4u", "HDPlay4u", request.url.toString(), ExtractorLinkType.M3U8) {
        referer = request.header("Referer") ?: HD_PLAY
    })
    return true
}
