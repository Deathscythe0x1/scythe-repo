package com.animevilla

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document

internal typealias Fetch = suspend (String, String) -> Document
internal suspend fun <T> optional(block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

internal data class Hub(val url: String, val quality: Int, val pack: Boolean)
internal data class Mirror(val url: String, val quality: Int, val name: String, val pack: Boolean)
private val height = Regex("""(?i)\b(360|480|720|1080|1440|2160)p\b""")
internal fun String.quality() = height.find(this)?.groupValues?.get(1)?.toIntOrNull() ?: 0
private val boxAddress = Regex("""https://(?:www\.)?hubcloud\.[a-z]+/drive/zd/[^/]+""")
private fun String.isWorker() = Regex("""https://[a-zA-Z0-9.-]+\.workers\.dev/.+""").matches(this)

internal object Mirrors {
    fun hubs(doc: Document, episode: Int?, hint: String): List<Hub> =
        doc.select(".card-body").flatMap { card ->
            val label = card.selectFirst("h5")?.text() ?: return@flatMap emptyList()
            val range = label.episodeRange()
            if (episode != null && (range == null || episode !in range)) return@flatMap emptyList()
            if (episode == null && range != null && range.first != range.last) return@flatMap emptyList()
            val pack = range != null && range.first != range.last
            card.select("a[href]").mapNotNull { link ->
                val url = link.absUrl("href")
                if (!Playback.isHub(url)) return@mapNotNull null
                Hub(url, label.quality().takeIf { it > 0 } ?: hint.quality(), pack)
            }
        }.distinctBy { it.url }

    fun next(doc: Document): String? = doc.select("a[href]").firstNotNullOfOrNull {
        val url = it.absUrl("href")
        url.takeIf { link -> link.startsWith("https://gamerxyt.com/hubcloud.php?") ||
            (it.id() == "download" && Playback.isHub(link)) }
    }

    fun sources(doc: Document, hub: Hub): List<Mirror> {
        val quality = doc.title().quality().takeIf { it != 0 } ?: hub.quality
        return buildList {
            for (s in Playback.streams(doc)) {
                if (s.server == "PixelServer" || s.url.isWorker() || s.url.onHost("buzzheavier.com"))
                    add(Mirror(s.url, quality, s.server, hub.pack))
            }
            for (a in doc.select("a#s3[href], a.btn[href]")) {
                val link = a.absUrl("href").replace(" ", "%20").replace("#", "%23")
                when {
                    link.isWorker() && a.text().contains("Download File", true) ->
                        add(Mirror(link, quality, "Download", hub.pack))
                    a.id() == "s3" && link.matches(Regex("""https://[a-z0-9.]+\.r2\.cloudflarestorage\.com/.+""")) ->
                        add(Mirror(link, quality, "FSL", hub.pack))
                    boxAddress.matches(link) && a.text().contains("TBOX", true) ->
                        add(Mirror(link, quality, "TBox", hub.pack))
                }
            }
        }.distinctBy { it.url }
    }

    // The public TBox page publishes a link only after its file is ready.
    fun readyBox(doc: Document): String? {
        for (script in doc.select("script:not([src])")) {
            val data = script.data()
            val marker = Regex("""\bS\s*=\s*(?=\{)""").find(data) ?: continue
            val state = runCatching { JSONTokener(data.substring(marker.range.last + 1)).nextValue() as? JSONObject }
                .getOrNull() ?: continue
            if (state.optString("state") != "ready" || (state.optJSONArray("links")?.length() ?: 0) > 1) continue
            return state.optString("link").replace(" ", "%20").replace("#", "%23").takeIf { it.isWorker() }
        }
        return null
    }
}

internal class Resolver(private val fetch: Fetch, private val probe: (String) -> Boolean = Playback::playable) {
    private val slots = Semaphore(3)
    private suspend fun <A, B : Any> List<A>.parallel(task: suspend (A) -> B?): List<B> = coroutineScope {
        map { item -> async { slots.withPermit { optional { task(item) } } } }.awaitAll().filterNotNull()
    }

    suspend fun resolve(data: JSONObject, casting: Boolean): List<Mirror> = withContext(Dispatchers.IO) {
        val episode = data.optInt("episode", -1).takeIf { it >= 0 }
        val season = data.optInt("season", 1)
        val ref = data.optString("page").takeIf { it.startsWith("$SITE/anime/") } ?: return@withContext emptyList()
        val groups = data.optJSONArray("groups") ?: return@withContext emptyList()
        val hubs = (0 until groups.length()).mapNotNull { groups.optJSONObject(it) }.parallel { item ->
            val url = item.optString("url").takeIf { it.onHost("hsalinks.in") } ?: return@parallel null
            Mirrors.hubs(fetch(url, ref), episode, item.optString("label"))
        }.flatten().distinctBy { it.url }.sortedByDescending { it.quality }.take(8)
        fromHubs(hubs, season, episode, casting)
    }

    suspend fun fromHubs(
        hubs: List<Hub>, season: Int, episode: Int?, casting: Boolean,
        backup: BackupFile? = null
    ): List<Mirror> = withContext(Dispatchers.IO) {
        val sources = hubs.parallel { hub ->
            val page = fetch(hub.url, if (backup == null) "https://hsalinks.in/" else "$FOUR/")
            if (backup != null && !backup.matches(page.title())) return@parallel null
            val server = Mirrors.next(page) ?: return@parallel null
            Mirrors.sources(fetch(server, hub.url), hub)
        }.flatten().distinctBy { it.url }
        val direct = sources.filter { !it.pack && it.name != "TBox" }.parallel { mirror ->
            mirror.takeIf { probe(it.url) }
        }
        if (direct.isNotEmpty()) return@withContext direct
        // A season pack is never a raw video. Match its exact episode, even if
        // the ZIP directory is unordered. Never offer device addresses to Cast.
        for (candidate in sources.sortedByDescending { it.quality }) {
            if (candidate.name != "TBox" && !candidate.pack) continue
            val result = optional {
                val link = if (boxAddress.matches(candidate.url))
                    Mirrors.readyBox(fetch(candidate.url, "https://gamerxyt.com/")) else candidate.url
                if (link == null) return@optional null
                if (!candidate.pack && probe(link)) return@optional candidate.copy(url = link)
                if (casting || !link.isWorker()) return@optional null
                val archive = PikaArchive.read(link, "https://gamerxyt.com/")
                val part = if (backup != null && candidate.pack) {
                    backup.member(archive.parts(season)) ?: return@optional null
                } else episode?.let { Part(season, it) }
                val video = archive.open(part, candidate.pack) ?: return@optional null
                PikaStream.serve(video)?.let { candidate.copy(url = it, name = "TBox • ZIP") }
            }
            if (result != null) return@withContext listOf(result)
        }
        emptyList()
    }
}
