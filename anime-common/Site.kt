package com.scythe.shared

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

internal data class Card(val name: String, val url: String, val image: String?)
internal data class EpisodeLink(val n: Int, val url: String)
internal data class Site(val label: String, val host: String, val home: String, val searchPath: String) {
    val root = "https://$host"
    fun owns(url: String) = runCatching {
        val u = URI(url)
        u.scheme == "https" && u.port in listOf(-1, 443) && u.userInfo == null &&
            u.host?.removePrefix("www.") == host
    }.getOrDefault(false)

    fun search(q: String) = if (host == "animepahe.pw") root + searchPath
        else root + searchPath + URLEncoder.encode(q.trim(), "UTF-8").replace("+", "%20")

    private fun detail(link: String): String? {
        if (!owns(link)) return null
        val path = URI(link).path.trimEnd('/')
        return when (host) {
            "anichan.to" -> path.takeIf { it.matches(Regex("/anime/[0-9]+/[^/]+")) }?.let { root + it }
            "anisuge.tv" -> path.substringBefore("/ep-").takeIf { it.matches(Regex("/anime/[^/]+")) }?.let { root + it }
            "anivault.tv" -> path.substringBefore("/ep-").takeIf { it.matches(Regex("/watch/[^/]+")) }?.let { root + it }
            "reanime.cz" -> path.replaceFirst("/watch/", "/anime/").takeIf { it.matches(Regex("/anime/[^/]+")) }?.let { root + it }
            "anidream.to", "animex.one" -> if (path.matches(Regex("/anime/[^/]+"))) root + path else null
            else -> link.takeIf { path.matches(Regex("""/(anime|title|watch|series|info|details|show|play|a|v)/[^/]+(?:/[^/]+)?""")) ||
                path == "/watch" && URI(link).query?.contains("id=") == true }
        }
    }

    fun cards(doc: Document): List<Card> {
        val result = linkedMapOf<String, Card>()
        for (a in doc.select("a[href], .anime-card[data-id]")) {
            val img = a.selectFirst("img")
            val name = listOfNotNull(a.attr("aria-label"), a.attr("title"), img?.attr("alt"),
                a.selectFirst(".title,.name,h2,h3,h4")?.text(), a.ownText())
                .map { it.trim() }.firstOrNull { it.length in 1..180 && !it.matches(Regex("(?i)(watch( now)?|details|play|episode [0-9]+)")) } ?: continue
            val href = if (host == "meguanime.com" && a.attr("data-id").toIntOrNull() != null)
                "$root/anime/" + a.attr("data-id") else a.absUrl("href")
            val url = detail(href) ?: continue
            if (adult.containsMatchIn("$name $url " + a.text())) continue
            val image = listOf("data-src","data-original","src").firstNotNullOfOrNull {
                img?.absUrl(it)?.takeIf { src -> src.startsWith("https://") }
            }
            if (result[url]?.image == null) result[url] = Card(name, url, image)
        }
        if (host == "animex.one") {
            // AnimeX renders most homepage cards after hydration.
            val row = Regex("""slug:"([a-z0-9-]+)-[a-z0-9]+",anilistId:(\d+),title:\{[^}]{0,700}?userPreferred:"([^"]+)"}[^}]{0,700}?extraLarge:"(https://[^"]+)"""")
            for (m in row.findAll(doc.data())) {
                val (_, slug, id, name, img) = m.groupValues
                val url = "$root/anime/$slug-$id"
                if (!adult.containsMatchIn(name + " " + slug)) result[url] = Card(name, url, img)
            }
        }
        return result.values.toList()
    }

    fun episodes(doc: Document, url: String): List<EpisodeLink> {
        if (!owns(url)) return emptyList()
        val path = URI(url).path.trimEnd('/')
        val id = path.substringAfterLast('/')
        val data by lazy { doc.data() }
        fun value(pattern: String) = Regex(pattern).find(data)?.groupValues?.get(1)?.toIntOrNull()
        fun Element?.number() = this?.text()?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() }
        val max = when (host) {
            "anisuge.tv" -> doc.selectFirst("span.sub").number()
            "anivault.tv" -> doc.selectFirst("#episode-list .total-count").number()
            "anichan.to" -> doc.select(".tp-fact").firstOrNull { it.text().startsWith("Sub") }.number()
            "reanime.cz" -> value("""\bsubbed:(\d+),dubbed:""")
            "anidream.to" -> value("""\blast_episode:(\d+)""")
            "animex.one" -> value("""\bepisodeCount:(\d+)""") ?: value("""nextAiringEpisode:\{airingAt:\d+,episode:(\d+)""")?.minus(1)
            else -> null
        }
        fun watch(n: Int): String? = when (host) {
            "anisuge.tv","anivault.tv" -> "$root$path/ep-$n"
            "anichan.to" -> "$root$path/$n"
            "anidream.to" -> "$root/watch?id=$id&n=$n"
            "reanime.cz" -> "$root/watch/$id?ep=$n"
            "animex.one" -> "$root/watch/$id-episode-$n"
            else -> null
        }
        if (max != null && max in 1..5000) return (1..max).mapNotNull { n -> watch(n)?.let { EpisodeLink(n,it) } }
        val links = sortedMapOf<Int, EpisodeLink>()
        for (a in doc.select("a[href]")) {
            val href = a.absUrl("href")
            if (!owns(href)) continue
            val n = episodeNumber.find(href)?.groupValues?.get(1)?.toIntOrNull()
                ?: a.attr("data-ep").toIntOrNull()
                ?: a.closest(".episodes,.episode-list,#episodes,[class*=episode-list]")?.let { a.text().trim().toIntOrNull() }
                ?: continue
            if (n !in 1..5000 || (watch(n) != null && href != watch(n))) continue
            if (watch(n) == null && !href.contains(id) && a.closest(".episodes,.episode-list,#episodes,[class*=episode-list]") == null) continue
            links[n] = EpisodeLink(n, href)
        }
        if (links.isEmpty() && doc.selectFirst("video,iframe[src*=/embed/]") != null) links[1] = EpisodeLink(1,url)
        return links.values.toList()
    }

    companion object {
        val adult = Regex("""(?i)\b(?:hentai|nsfw|xxx|pornographic|adult only)\b|18\+""")
        val episodeNumber = Regex("""(?i)(?:[?&](?:ep|episode|n)=|[/-](?:ep(?:isode)?-?)?)(\d{1,4})(?:[/?&#]|$)""")
    }
}
