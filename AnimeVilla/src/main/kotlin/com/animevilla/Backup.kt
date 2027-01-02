package com.animevilla

import org.json.JSONObject
import org.jsoup.nodes.Document
import java.net.URLEncoder

internal const val FOUR = "https://4khdhub.lol"
private fun String.key() = lowercase().replace(Regex("""[\s._-]+"""), " ").trim()
private val suffix = Regex("""(?i)\s+Hindi(?: Dubbed)?$""")
private val seasonSuffix = Regex("""(?i)\s+S(?:eason)?\s*(\d+)$""")
private val filePart = Regex("""^(.+?) s(\d+)(?:e(\d+))? """)
private val hindi = Regex("""(?i)\bHindi\b""")

internal data class BackupFile(
    val title: String, val target: Part, val pack: Boolean,
    val count: Int, val previous: Int?
) {
    fun matches(name: String): Boolean {
        val fields = filePart.find(name.key())?.groupValues ?: return false
        return fields[1] == title.key() && fields[2].toIntOrNull() == target.season &&
            if (pack) fields[3].isEmpty() && name.endsWith(".zip", true)
            else fields[3].toIntOrNull() == target.episode && hindi.containsMatchIn(name)
    }

    // Some season ZIPs use series-wide numbering. Require a complete run
    // consistent with the individual episode listings, including prior seasons.
    fun member(parts: List<Part>): Part? {
        if (target.episode !in 1..count || parts.size != count || parts.any { it.season != target.season }) return null
        val numbers = parts.map { it.episode }.sorted()
        val offset = numbers.first() - 1
        if (offset != 0 && offset != previous) return null
        if (numbers != (1..count).map { it + offset }) return null
        return target.copy(episode = target.episode + offset)
    }
}

internal class Backup(
    private val fetch: Fetch, private val redirect: suspend (String) -> String?, private val resolver: Resolver
) {
    suspend fun resolve(data: JSONObject, casting: Boolean): List<Mirror> {
        val page = data.optString("page").takeIf { it.startsWith("$SITE/anime/") } ?: return emptyList()
        val target = Part(data.optInt("season"), data.optInt("episode"))
        if (target.season !in 1..99 || target.episode !in 1..9999) return emptyList()
        // v1 episode payloads predate the title field.
        val raw = data.optString("title").ifBlank {
            Catalog.show(fetch(page, "$SITE/"))?.takeUnless { it.movie }?.title ?: return emptyList()
        }.replace(suffix, "")
        val season = seasonSuffix.find(raw)?.groupValues?.get(1)?.toIntOrNull()
        if (season != null && season != target.season) return emptyList()
        val title = raw.replace(seasonSuffix, "").trim()
        if (title.isBlank()) return emptyList()
        val query = URLEncoder.encode(title, "UTF-8")
        val search = fetch("$FOUR/?s=$query&pagex=1", "$FOUR/")
        val url = search.select("a.movie-card[href]").filter {
            it.selectFirst(".movie-card-title")?.text()?.key() == title.key()
        }.map { it.absUrl("href") }.distinct().singleOrNull {
            it.matches(Regex("""$FOUR/[a-z0-9-]+-series-\d+/?"""))
        } ?: return emptyList()
        val doc = fetch(url, "$FOUR/")
        if (doc.selectFirst("h1.page-title")?.text()?.key() != title.key()) return emptyList()
        for ((candidate, file) in candidates(doc, title, target, casting)) {
            val hub = optional { redirect(candidate.url) }?.takeIf(Playback::isHub) ?: continue
            val mirrors = resolver.fromHubs(listOf(candidate.copy(url = hub)), target.season, target.episode, casting, file)
            if (mirrors.isNotEmpty()) return mirrors.map { it.copy(name = "4KHDHub • " + it.name) }
        }
        return emptyList()
    }

    internal fun candidates(doc: Document, title: String, target: Part, casting: Boolean): List<Pair<Hub, BackupFile>> {
        val items = doc.select(".episode-download-item")
        val episodes = items.mapNotNull { item ->
            val name = item.selectFirst(".episode-file-title")?.text() ?: return@mapNotNull null
            // Only count the same Hindi listings we accept as individual files.
            // Other releases on this page may include specials or absolute numbering.
            if (!hindi.containsMatchIn(name)) return@mapNotNull null
            val fields = filePart.find(name.key())?.groupValues ?: return@mapNotNull null
            if (fields[1] != title.key()) return@mapNotNull null
            Part(fields[2].toIntOrNull() ?: return@mapNotNull null, fields[3].toIntOrNull() ?: return@mapNotNull null)
        }.distinct().groupBy({ it.season }, { it.episode })
        fun count(s: Int): Int? {
            val numbers = episodes[s]?.sorted() ?: return null
            return numbers.size.takeIf { numbers == (1..it).toList() }
        }
        val previous = (1 until target.season).map { count(it) }
        val file = BackupFile(title, target, false, count(target.season) ?: 0,
            if (null in previous) null else previous.filterNotNull().sum())
        val pack = file.copy(pack = true)
        return buildList<Pair<Hub, BackupFile>> {
            fun addLinks(row: org.jsoup.nodes.Element, name: String, match: BackupFile) {
                if (!match.matches(name)) return
                for (link in row.select("a[href]:contains(HubCloud)")) {
                    val href = link.absUrl("href")
                    if (Playback.isRedirect(href) || Playback.isHub(href))
                        add(Hub(href, name.quality(), match.pack) to match)
                }
            }
            if (!casting && target.episode in 1..file.count) {
                for (row in doc.select("div[id^=content-file]")) {
                    if (!hindi.containsMatchIn(row.text())) continue
                    addLinks(row, row.selectFirst(".file-title")?.text() ?: continue, pack)
                }
            }
            for (row in items) addLinks(row, row.selectFirst(".episode-file-title")?.text() ?: continue, file)
        }.distinctBy { it.first.url }.sortedBy { it.first.quality }.take(3)
    }
}
