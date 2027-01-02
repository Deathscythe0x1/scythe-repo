package com.animevilla

import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

internal const val SITE = "https://animevilla.net"
internal data class Part(val season: Int, val episode: Int)
internal data class Card(val title: String, val url: String, val poster: String?, val movie: Boolean)
internal data class Group(val url: String, val label: String, val season: Int?, val range: IntRange?)
internal data class Show(
    val title: String, val movie: Boolean, val poster: String?, val synopsis: String?,
    val year: Int?, val tags: List<String>, val season: Int, val watch: String?, val groups: List<Group>
)
internal data class EpisodeRow(val number: Int, val key: String, val servers: List<String>)

internal fun String.onHost(vararg hosts: String): Boolean = runCatching {
    val uri = URI(this)
    uri.scheme == "https" && uri.userInfo == null && uri.port in listOf(-1, 443) &&
        uri.host?.lowercase()?.removePrefix("www.") in hosts
}.getOrDefault(false)

private val seasonTag = Regex("""(?i)\bS(?:eason)?[ .-]*(\d{1,3})(?:\b|(?=E\d))""")
private val episodeTag = Regex("""(?i)(?:\b|(?<=\d))E(?:p(?:isodes?)?)?[ .:#-]*(\d{1,4})\b(?:\s*[-–]\s*(\d{1,4}))?""")
private fun String.season() = seasonTag.find(this)?.groupValues?.get(1)?.toIntOrNull()
internal fun String.episodeRange(): IntRange? {
    val parts = episodeTag.find(this)?.groupValues ?: return null
    val start = parts[1].toInt()
    val end = parts[2].toIntOrNull() ?: start
    return (start..end).takeIf { end in start..(start + 1499) }
}

// Called by the shared ZIP reader. Do not match a season pack to episode one.
internal fun String.part(defaultSeason: Int): Part? {
    val range = episodeRange() ?: return null
    if (range.first != range.last) return null
    return Part(season() ?: defaultSeason, range.first)
}

internal object Catalog {
    val rows = listOf(
        "" to "Latest episodes", "trending" to "Trending", "status/ongoing" to "Ongoing",
        "status/anime-movies" to "Anime movies", "status/completed" to "Completed",
        "status/fan-dubbed" to "Fan dubbed", "status/doraemon-movies-hindi" to "Doraemon movies",
        "genre/action" to "Action", "genre/adventure" to "Adventure", "genre/comedy" to "Comedy",
        "genre/fantasy" to "Fantasy", "genre/romance" to "Romance", "az-list" to "A–Z"
    )

    fun page(section: String, number: Int): String {
        require(rows.any { it.first == section } && number > 0)
        if (section.isEmpty() || section == "trending") return "$SITE/"
        return "$SITE/$section/" + if (number == 1) "" else "page/$number/"
    }

    fun searchUrl(query: String) = "$SITE/search/?s_keyword=" + URLEncoder.encode(query.trim(), "UTF-8")

    private fun Element.titleText() = selectFirst("[data-en-title]")?.text()?.ifBlank { null }
        ?: selectFirst("[data-nt-title]")?.text() ?: text()

    fun cards(doc: Document, section: String): List<Card> {
        val trending = section == "trending"
        val roots = if (trending) doc.select(".swiper-trending .swiper-slide")
            else doc.select(".kira-anime").mapNotNull { it.parent() }
        return roots.mapNotNull { root ->
            val a = root.selectFirst(if (trending) "a[href*=/anime/]" else
                "h2 a[href*=/anime/], h3 a[href*=/anime/]") ?: return@mapNotNull null
            val href = a.absUrl("href")
            if (!href.startsWith("$SITE/anime/")) return@mapNotNull null
            val title = a.titleText().trim().ifEmpty { return@mapNotNull null }
            if (title.contains("hentai", true) || href.contains("hentai", true)) return@mapNotNull null
            val image = root.selectFirst("img")
            val poster = image?.absUrl("data-src")?.ifEmpty { image.absUrl("src") }
            val movie = section.endsWith("movies") || section.endsWith("movies-hindi") ||
                root.select(".kira-anime span").any { it.text().equals("Movie", true) } ||
                Regex("""(?i)\bmovie\b""").containsMatchIn(title)
            Card(title, href, poster, movie)
        }.distinctBy { it.url }
    }

    fun next(doc: Document, number: Int) = doc.select("a.page-numbers[href],a[rel=next]").any {
        it.absUrl("href").substringBefore('?').trimEnd('/').endsWith("/page/${number + 1}")
    }

    fun show(doc: Document): Show? {
        val title = doc.selectFirst("h1")?.titleText()?.trim()?.ifBlank { null } ?: return null
        val watch = doc.select("a[href]").firstNotNullOfOrNull {
            it.absUrl("href").takeIf { link -> link.onHost("avstream.org") }
        }
        val groups = doc.select(".download-section-item").flatMap { element ->
            val label = element.selectFirst(".download-section-item-res")?.text().orEmpty()
            element.select("a.download-section-item-link[href]").mapNotNull { a ->
                val url = a.absUrl("href")
                if (!url.onHost("hsalinks.in")) return@mapNotNull null
                Group(url, label, label.season(), label.episodeRange())
            }
        }.distinctBy { it.url }
        val meta = doc.select("li.list-none")
        val aired = meta.firstOrNull { it.text().startsWith("Aired:", true) }?.text().orEmpty()
        val tags = meta.select("a[href*=/genre/]").eachText().distinct()
        if (tags.any { it.equals("Hentai", true) } || title.contains("hentai", true)) return null
        val movie = doc.selectFirst(".anime-metadata a[href*=/anime-type/movie/]") != null ||
            doc.select(".anime-metadata li").any { it.text().equals("Movie", true) } ||
            (title.contains("Movie", true) && groups.none { it.range != null })
        val synopsis = doc.selectFirst("[data-synopsis]")?.clone()?.apply { select("h2, h3").remove() }
            ?.text()?.trimStart(' ', '-', '–')?.ifBlank { null }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
        val poster = doc.selectFirst("img.attachment-featuredthumb")?.absUrl("src")?.ifBlank { null }
            ?: doc.selectFirst("meta[property=og:image]")?.absUrl("content")
        return Show(title, movie, poster, synopsis,
            Regex("""\b(?:19|20)\d{2}\b""").find(aired)?.value?.toInt(), tags,
            title.season() ?: groups.firstNotNullOfOrNull { it.season } ?: 1, watch, groups)
    }

    fun episodes(player: Document): List<EpisodeRow> {
        val data = player.select("script:not([src])").firstNotNullOfOrNull { script ->
            val js = script.data()
            val match = Regex("""window\.ESP_DATA\s*=\s*""").find(js) ?: return@firstNotNullOfOrNull null
            runCatching { JSONTokener(js.substring(match.range.last + 1)).nextValue() as? JSONObject }.getOrNull()
        } ?: return emptyList()
        val rows = data.optJSONArray("episodes") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val number = row.optInt("number", -1).takeIf { it >= 0 } ?: return@mapNotNull null
            val servers = row.optJSONArray("servers") ?: return@mapNotNull null
            val urls = (0 until servers.length()).mapNotNull { j ->
                servers.optJSONObject(j)?.optString("url")?.takeIf { it.startsWith("https://") }
            }
            EpisodeRow(number, row.optString("key").ifBlank { number.toString() }, urls)
        }.distinctBy { it.number }.sortedBy { it.number }
    }
}
