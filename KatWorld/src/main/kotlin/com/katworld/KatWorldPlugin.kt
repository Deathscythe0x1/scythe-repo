package com.katworld

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.net.URI
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.CancellationException

@CloudstreamPlugin
class KatWorldPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(PikaHDProvider())
        registerMainAPI(KatMovieHDProvider())
        registerMainAPI(MoviesBabaProvider())
        registerMainAPI(KatDramaProvider())
        registerMainAPI(KatMovie4KProvider())
        registerMainAPI(KatMovie18Provider())
    }
}

internal enum class Site(
    val key: String, val home: String,
    val series: TvType = TvType.TvSeries, val movie: TvType = TvType.Movie
) {
    PIKA("PikaHD", "https://pikahd.co", TvType.Anime, TvType.AnimeMovie),
    HD("KatmovieHD", "https://katmoviehd.org"),
    BABA("MoviesBaba", "https://moviesbaba.lol"),
    DRAMA("KatDrama", "https://katdrama.my", TvType.AsianDrama),
    UHD("Katmovie4K", "https://katmovie4k.com"),
    ADULT("Katmovie18", "https://new.katmovie18.my", TvType.NSFW, TvType.NSFW);

    fun accepts(host: String): Boolean {
        val labels = host.lowercase().split('.')
        val brand = labels.indexOf(key.lowercase())
        return brand >= 0 && (brand == labels.size - 2 ||
            (brand == labels.size - 3 && labels[brand + 1] in setOf("co", "com", "org", "net")
                && labels.last().length == 2))
    }
}

class PikaHDProvider : KatWorldBaseProvider(Site.PIKA)
class KatMovieHDProvider : KatWorldBaseProvider(Site.HD)
class MoviesBabaProvider : KatWorldBaseProvider(Site.BABA)
class KatDramaProvider : KatWorldBaseProvider(Site.DRAMA)
class KatMovie4KProvider : KatWorldBaseProvider(Site.UHD)
class KatMovie18Provider : KatWorldBaseProvider(Site.ADULT)

// CloudStream needs the row names before the first network request. Keep the
// website's category keys here and resolve their paths on the current domain.
private fun Site.sections(): List<MainPageData> {
    val rows = when (this) {
        Site.ADULT -> listOf(
            "series" to "Series",
            "dubbed-movie" to "Dubbed Movies",
            "hindi-dubbed" to "Hindi Dubbed",
            "dual-audio" to "Dual Audio",
            "english-subtitles" to "English Subtitles",
            "in-english-only" to "English",
            "korean" to "Korean",
            "romance" to "Romance",
            "drama" to "Drama",
            "thriller" to "Thriller"
        )
        Site.HD -> listOf(
            "movie" to "Movies",
            "hindi-dubbed" to "Hindi Dubbed",
            "tv-series-dubbed" to "Dubbed TV Series",
            "dual-audio" to "Dual Audio",
            "bollywood" to "Bollywood",
            "south-indian" to "South Indian",
            "hollywood-eng" to "Hollywood in English",
            "hindi-webseries" to "Hindi Web Series",
            "4k-uhd" to "4K UHD",
            "netflix" to "Netflix",
            "korean-drama" to "Korean Drama in Hindi",
            "animated" to "Animated",
            "action" to "Action",
            "comedy" to "Comedy",
            "thriller" to "Thriller",
            "horror" to "Horror"
        )
        Site.PIKA -> listOf(
            "anime-hindi-dubbed" to "Hindi Dubbed Anime",
            "movie" to "Movies",
            "anime-dubbed" to "English Dubbed Anime",
            "anime-eng-subbed" to "English Subbed Anime",
            "tv-shows" to "TV Shows",
            "complete-season" to "Complete Seasons",
            "dual-audio" to "Dual Audio",
            "isekai" to "Isekai",
            "action" to "Action",
            "fantasy" to "Fantasy",
            "romance" to "Romance"
        )
        Site.DRAMA -> listOf(
            "korean-drama-in-hindi" to "Korean Drama in Hindi",
            "korean-movies" to "Korean Movies",
            "chinese-drama-in-hindi" to "Chinese Drama in Hindi",
            "japanese-drama-in-hindi" to "Japanese Drama in Hindi",
            "turkish-drama-in-hindi" to "Turkish Drama in Hindi",
            "thai-tv-series-in-hindi" to "Thai Series in Hindi",
            "hindi-dubbed" to "Hindi Dubbed",
            "complete-season" to "Complete Seasons",
            "netflix" to "Netflix",
            "romance" to "Romance",
            "thriller" to "Thriller"
        )
        Site.BABA -> listOf(
            "movie" to "Movies",
            "hindi-dubbed" to "Hindi Dubbed",
            "bollywood" to "Bollywood",
            "south-indian" to "South Indian",
            "web-series" to "Web Series",
            "dual-audio" to "Dual Audio",
            "punjabi" to "Punjabi"
        )
        Site.UHD -> listOf(
            "dubbed-movie" to "4K Dubbed Movies",
            "hindi-dubbed" to "4K Hindi Dubbed",
            "dual-audio" to "4K Dual Audio",
            "action" to "4K Action",
            "adventure" to "4K Adventure"
        )
    }
    val latest = if (this == Site.UHD) "4K Releases" else "Latest Releases"
    return mainPageOf("" to latest, *rows.toTypedArray())
}

private const val PORTAL = "https://katworld.net/"
private val headers = mapOf(
    "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
    "Accept-Language" to "en-US,en;q=0.9"
)
private inline fun <T> attempt(block: () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private fun String.host() = URI(this).host.lowercase()
private fun String.origin() = URI(this).let { it.scheme + "://" + it.rawAuthority }
private fun String.path() = URI(this).path.orEmpty().lowercase()
private fun String.isPortal() = host() in setOf("katworld.net", "www.katworld.net")
private fun String.on(domain: String) = host() == domain || host().endsWith("." + domain)
private fun String.resolveHttp(value: String): String? = attempt {
    val raw = value.trim().substringBefore('#').replace(" ", "%20").replace("|", "%7C")
    if (raw.isBlank() || raw.contains('\\')) return null
    val uri = if (raw.startsWith("?")) URI(substringBefore('?') + raw) else URI(this).resolve(raw)
    val h = uri.host?.lowercase() ?: return null
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null ||
        !h.contains('.') || h.endsWith(".local") || h.endsWith(".localhost") ||
        h.last().isDigit() || h.contains(':') || uri.port !in listOf(-1, 80, 443)) return null
    uri.toASCIIString()
}
private fun Element.firstAttr(vararg keys: String): String =
    keys.firstNotNullOfOrNull { attr(it).trim().ifEmpty { null } }.orEmpty()

internal data class Reply(val status: Int, val location: String? = null, val body: String = "")
internal typealias Fetch = suspend (String, String?) -> Reply

private suspend fun fetch(url: String, ref: String?): Reply {
    val response = app.get(url, headers = headers, referer = ref, allowRedirects = false, timeout = 12)
    return response.okhttpResponse.use {
        Reply(response.code, response.headers["Location"],
            if (response.code in 200..299) response.text else "")
    }
}

private data class Page(val url: String, val doc: Document) {
    val scripts by lazy { doc.select("script:not([src])").map { it.data() } }
    // SvelteKit emits JS object literals with unquoted keys. Read only the data object,
    // never evaluate a script or try to match nested HTML with a regular expression.
    val objects by lazy {
        scripts.mapNotNull { code ->
            val start = deferred.find(code) ?: return@mapNotNull null
            attempt { JSONTokener(code.substring(start.range.last + 1)).nextValue() as? JSONObject }
        }
    }
    val data by lazy { objects.firstNotNullOfOrNull { it.optJSONObject("data") } }
    val meta by lazy {
        scripts.firstNotNullOfOrNull { code ->
            val start = postMeta.find(code) ?: return@firstNotNullOfOrNull null
            attempt { (JSONTokener(code.substring(start.range.last + 1)).nextValue() as? JSONObject)
                ?.optJSONObject("data") }
        }
    }
    companion object {
        val deferred = Regex("""\.resolve\(\s*\{\s*id:\s*\d+\s*,\s*data:\s*""")
        val postMeta = Regex("""\bpost_meta:\s*""")
    }
}

private fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key).trim()
private fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }

private val refreshUrl = Regex("""(?i)\burl\s*=\s*['"]?([^'";\s]+)""")
private val scriptRedirect = Regex("""(?i)^\s*(?:window\.)?location(?:\.href\s*=|\s*=|\.replace\(|\.assign\()\s*['"]([^'"]+)['"]""")
private suspend fun readPage(
    start: String, ref: String?, http: Fetch, allowed: (String) -> Boolean
): Page {
    var url = start
    val seen = mutableSetOf<String>()
    repeat(7) {
        if (!allowed(url) || !seen.add(url)) throw ErrorLoadingException("Unexpected redirect")
        val reply = http(url, ref)
        val next = when (reply.status) {
            in 300..399 -> reply.location
            in 200..299 -> {
                val doc = Jsoup.parse(reply.body, url)
                val refresh = doc.selectFirst("meta[http-equiv=refresh]")?.attr("content").orEmpty()
                val literal = if (doc.select("a[href]").size <= 1 && !reply.body.contains("post_content:"))
                    doc.select("script:not([src])").firstNotNullOfOrNull {
                        scriptRedirect.find(it.data())?.groupValues?.get(1)
                    } else null
                val target = refreshUrl.find(refresh)?.groupValues?.get(1) ?: literal
                if (target == null) return Page(url, doc)
                target
            }
            else -> throw ErrorLoadingException("HTTP " + reply.status + " from " + url.host())
        }
        url = next?.let { url.resolveHttp(it) } ?: throw ErrorLoadingException("Invalid redirect")
    }
    throw ErrorLoadingException("Too many redirects")
}

private fun Page.portalTarget(site: Site): String? {
    val key = site.key.lowercase()
    return doc.select("a[href]").firstNotNullOfOrNull { a ->
        val target = url.resolveHttp(a.attr("href")) ?: return@firstNotNullOfOrNull null
        val queryKey = URI(target).rawQuery.orEmpty().split('&')
            .firstOrNull { it.startsWith("type=", true) }?.substringAfter('=')?.lowercase()
        val label = (a.text() + " " + a.attr("title")).lowercase().replace(" ", "")
        target.takeIf { it != url && (queryKey == key || queryKey == null && key in label) &&
            (it.isPortal() || site.accepts(it.host())) }
    }
}

private fun Page.categoryPaths(): Map<String, String> {
    val paths = mutableMapOf<String, String>()
    val slug = Regex("[a-z0-9-]+")
    for (obj in objects) {
        for (row in obj.optJSONArray("data")?.objects().orEmpty()) {
            val key = row.string("slug")
            if (slug.matches(key)) paths[key] = "category/" + key
        }
    }
    // WordPress menus can include a parent category in the permalink.
    for (anchor in doc.select("a[href*=/category/]")) {
        val link = url.resolveHttp(anchor.attr("href")) ?: continue
        if (link.host() != url.host()) continue
        val path = link.path().trim('/')
        if (path.startsWith("category/") && path.split('/').all { slug.matches(it) })
            paths[path.substringAfterLast('/')] = path
    }
    if ("movie" !in paths) paths["dubbed-movie"]?.let { paths["movie"] = it }
    return paths
}

private data class Endpoint(
    val base: String, val svelte: Boolean, val owner: Site, val expires: Long,
    val categories: Map<String, String>
) {
    fun route(site: Site, query: String?, page: Int, section: String = ""): String? {
        val four = site == Site.UHD && owner == Site.HD
        val category = when {
            query != null -> ""
            four -> "category/4k-uhd"
            section.isEmpty() -> ""
            else -> categories[section] ?: return null
        }
        val params = mutableListOf<String>()
        val path = if (svelte) {
            if (page > 1) params.add("page=" + page)
            category
        } else {
            (if (category.isEmpty()) "" else category + "/") + if (page > 1) "page/" + page + "/" else ""
        }
        if (query != null) params.add((if (svelte) "q=" else "s=") + URLEncoder.encode(query, "UTF-8"))
        return base + "/" + path + if (params.isEmpty()) "" else params.joinToString("&", "?")
    }
}

private val resolution = Regex("""(?i)\b(?:2160p|1440p|1080p|720p|576p|480p|360p|4k)\b""")
private val uhd = Regex("""(?i)\b(?:2160p|4k|uhd)\b""")
private val release = Regex("""(?i)\b(?:web[ .-]?(?:dl|rip)|blu[ .-]?ray|hdcam|camrip|hdrip|dvdrip|hdtv|2160p|1080p|720p|480p|4k|uhd)\b""")
private val yearPattern = Regex("""\b(?:19|20)\d{2}\b""")
private val seasonPattern = Regex("""(?i)\b(?:season|s)[ ._:#-]*(\d{1,3})(?=\b|e\d)""")
private val episodePattern = Regex("""(?i)(?:\bs(?:eason)?[ ._:-]*(\d{1,3})[ ._:-]*|\b)(?:episodes?|ep|e)[ ._:#-]*(\d{1,4})\b""")
private val crossPattern = Regex("""(?i)\b(\d{1,2})x(\d{1,3})\b""")
private val seriesPattern = Regex("""(?i)\b(?:episodes?|web series|tv series|anime series|series|season\s*\d+|s\d{1,3}(?:e\d+)?)\b""")
private val suffix = Regex("""(?i)\s+(?:full movie\b|(?:in )?hindi (?:dub|hq|org|dual)|dual audio|multi audio|english \((?:org|dub)|all episodes|\[(?:dual|multi|triple|full|web|hd|sub|dub|cam)|\|\s).*$""")
private fun clean(raw: String): String {
    val value = raw.replace(Regex("""(?i)^download\s+"""), "").replace(Regex("""\s+"""), " ").trim()
    val title = value.replace(suffix, "")
    val cut = release.find(title)?.range?.first ?: title.length
    return title.take(cut).trimEnd(' ', '-', '|', '[', '–', ':').ifBlank { value }
}
private fun quality(raw: String): SearchQuality? = when {
    uhd.containsMatchIn(raw) -> SearchQuality.FourK
    else -> getQualityFromString(release.find(raw)?.value?.replace(Regex("[ .-]"), ""))
        ?: if (resolution.containsMatchIn(raw)) SearchQuality.HD else null
}

private val placeholder = Regex("""(?i)(?:placeholder|blank\.|spacer\.|loading\.|/logo[.-]|avatar|favicon|pixel\.)""")
private fun Element.poster(base: String): String? {
    val sizes = firstAttr("data-srcset", "data-lazy-srcset", "srcset").split(',').map { it.trim() }
        .sortedByDescending { it.substringAfterLast(' ').dropLast(1).toIntOrNull() ?: 0 }
        .map { it.substringBefore(' ') }
    return (listOf(attr("data-src"), attr("data-lazy-src"), attr("data-original")) + sizes + attr("src"))
        .firstNotNullOfOrNull { base.resolveHttp(it)?.takeUnless { src -> placeholder.containsMatchIn(src) } }
}

private data class Post(val raw: String, val url: String, val poster: String?, val categories: Set<String>)
private data class Listing(val posts: List<Post>, val next: Boolean)
private val ignorePath = Regex("""(?i)^/(?:category|tag|page|author|wp-[^/]*|dmca|how-to-download|contact(?:-us)?|privacy-policy|disclaimer|vpn|feed|pikahd|katdrama|moviesbaba|go|search)(?:/|$)""")
private val cards = "article, .post, .post-item, .blog-post, .result-item, .grid-item, .movie-item, .fe-card, .item, ul.recent-posts li"
private val headings = "h1 a[href], h2 a[href], h3 a[href], h4 a[href], .entry-title a[href], .post-title a[href], .title a[href]"

private fun Page.listing(owner: Site, number: Int): Listing? {
    val records = data?.optJSONArray("items")
    val found = linkedMapOf<String, Post>()
    fun add(raw: String, href: String, image: String?, categories: Set<String>) {
        val link = url.resolveHttp(href) ?: return
        if (!owner.accepts(link.host()) || ignorePath.containsMatchIn(link.path()) ||
            (link.path().trim('/').isEmpty() && URI(link).rawQuery?.startsWith("p=") != true) ||
            raw.isBlank() || raw.equals("read more", true)) return
        val key = link.trimEnd('/')
        val old = found[key]
        if (old == null || old.poster == null && image != null)
            found[key] = Post(raw.trim(), link, image, categories)
    }
    if (records != null) {
        for (item in records.objects()) {
            if (item.string("post_status").let { it.isNotEmpty() && it != "publish" }) continue
            val slug = item.string("slug").trim('/')
            if (slug.isEmpty()) continue
            val tags = item.optJSONArray("categories")
            val categories = if (tags == null) emptySet() else
                (0 until tags.length()).map { tags.optString(it) }.toSet()
            add(Parser.unescapeEntities(item.string("post_title"), false), "/" + slug,
                url.resolveHttp(item.string("thumbnail_image")), categories)
        }
        val info = data ?: return null
        val pages = info.optInt("totalPages", -1)
        val n = info.optInt("page", number)
        if (n != number) return null
        return Listing(found.values.toList(), if (pages > 0) n < pages
            else records.length() >= info.optInt("perPage", 12).coerceAtLeast(1))
    }
    fun fromCard(card: Element) {
        val anchor = card.selectFirst(headings) ?: card.selectFirst("a[rel=bookmark], a[title][href]")
            ?: card.selectFirst("a[href]:has(img)") ?: card.selectFirst("a[href]") ?: return
        val img = card.selectFirst("img:not(.avatar)")
        val raw = anchor.text().ifBlank { anchor.attr("title") }.ifBlank { img?.attr("alt").orEmpty() }
        val categories = card.classNames().filter { it.startsWith("category-") }
            .map { it.removePrefix("category-") }.toSet()
        add(raw, anchor.attr("href"), img?.poster(url), categories)
    }
    doc.select(cards).forEach(::fromCard)
    if (found.isEmpty()) {
        doc.select(headings + ", a[href]:has(img), a[rel=bookmark]").forEach { a ->
            if (a.closest("header, nav, footer, aside, .menu") == null) fromCard(a)
        }
    }
    if (found.isEmpty() && doc.selectFirst(".no-results, .not-found, .search-no-results, body.search") == null)
        return null
    val next = doc.select("a[rel=next], link[rel=next], a.next, .page-numbers[href], .pagination a").any {
        it.attr("href").contains("/page/" + (number + 1)) || it.hasClass("next") || it.attr("rel") == "next"
    }
    return Listing(found.values.toList(), next && found.isNotEmpty())
}

internal data class Part(val season: Int, val episode: Int)
private fun String.seasonNumber() = seasonPattern.find(this)?.groupValues?.get(1)?.toIntOrNull()
internal fun String.part(defaultSeason: Int): Part? {
    val m = episodePattern.find(this) ?: crossPattern.find(this) ?: return null
    val number = m.groupValues[2].toIntOrNull() ?: return null
    if (number > 999 || Regex("""^\s*(?:-|–|to)\s*\d{1,4}\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(drop(m.range.last + 1))) return null
    return Part(m.groupValues[1].toIntOrNull() ?: defaultSeason, number)
}
private val caption = Regex("""(?i)\.(?:srt|vtt|ass|ssa|ttml)$""")
private val video = Regex("""(?i)\.(?:mp4|m4v|mkv|webm|mov|m3u8|mpd)$""")
private val skipFile = Regex("""(?i)\.(?:jpg|jpeg|png|gif|webp|svg|zip|rar|7z|apk|exe|pdf|torrent)$""")
private val skipHost = listOf("katworld.net", "t.me", "telegram.me", "telegram.org", "whatsapp.com",
    "instagram.com", "facebook.com", "twitter.com", "x.com", "youtube.com", "youtu.be", "imdb.com",
    "themoviedb.org", "catimages.org", "google.com", "pinterest.com", "discord.gg")
private val playText = Regex("""(?i)\b(?:play|watch|stream|server|mirror|download|links?|hevc|x26[45]|subs?|subtitles?|hd|sd)\b""")
private val resetText = Regex("""(?i)\b(?:season pack|zip pack|all episodes|complete series|storyline|screenshots|trailer|review of)\b""")
private val mediaSelector = "a[href], iframe[src], iframe[data-src], video[src], video[data-src], video source, track[src], [data-video], [data-embed]"
private val brokenPlayer = Regex("""^https://links\.kmhd\.me(play|file|pack)(?=[/?])""", RegexOption.IGNORE_CASE)
private fun String.playerUrl() = brokenPlayer.replaceFirst(this, "https://links.kmhd.me/$1")
private fun String.isZip() = path().endsWith(".zip") ||
    URI(this).query.orEmpty().split('&').any { it.endsWith(".zip", true) }
private fun String.isPackPage() = on("kmhd.me") && (path() == "/pack" || path().startsWith("/pack/"))
private val zipLabel = Regex("""(?i)\bzip\b""")
private val packLabel = Regex("""(?i)\b(?:season pack|complete season|all episodes|zip pack|(?:season|episodes?)\s*\d+\s*[-–]\s*\d+)""")
private data class Source(
    val url: String, val ref: String, val sub: String = "", val label: String = "",
    val target: Part? = null, val pack: Boolean = false, val archive: Boolean = false
) {
    fun json(): JSONObject = JSONObject().put("url", url).put("ref", ref).put("sub", sub).put("label", label).apply {
        target?.let { put("season", it.season).put("episode", it.episode) }
        if (pack) put("pack", true)
        if (archive) put("archive", true)
    }
}
private fun List<Source>.encode(): String {
    if (isEmpty() || all { it.sub.isNotEmpty() }) return ""
    val array = JSONArray()
    distinctBy { it.url to it.sub }.forEach { array.put(it.json()) }
    return array.toString()
}
private fun decode(data: String, base: String): List<Source> {
    if (!data.trimStart().startsWith("[")) return data.split('|').mapNotNull {
        base.resolveHttp(it)?.let { link -> Source(link, base) }
    }
    val rows = attempt { JSONArray(data).objects() }.orEmpty()
    return rows.mapNotNull {
        val ref = base.resolveHttp(it.string("ref")) ?: base
        val url = ref.resolveHttp(it.string("url")) ?: return@mapNotNull null
        val part = if (it.has("episode")) Part(it.optInt("season", 1), it.optInt("episode")) else null
        Source(url, ref, it.string("sub"), it.string("label"), part, it.optBoolean("pack"), it.optBoolean("archive"))
    }
}

private fun Element.asSource(base: String, inEpisode: Boolean, pika: Boolean = false): Source? {
    val raw = firstAttr("data-video", "data-embed", "data-src", "href", "src")
    val url = base.resolveHttp(if (pika) raw.trim().playerUrl() else raw) ?: return null
    val path = url.path()
    val text = text().ifBlank { firstAttr("title", "label") }
    val archive = pika && (url.isZip() || (zipLabel.containsMatchIn(text) && !url.on("kmhd.me")))
    if (skipHost.any { url.on(it) } || (skipFile.containsMatchIn(path) && !(pika && path.endsWith(".zip"))) ||
        path == "/directlink" || path.contains("join-whatsapp") ||
        path.startsWith("/category/") || path.startsWith("/tag/") || url == base) return null
    val isSub = tagName() == "track" || caption.containsMatchIn(path)
    if (tagName() == "track" && attr("kind").lowercase() !in setOf("", "captions", "subtitles")) return null
    if (!archive && !isSub && !video.containsMatchIn(path) && tagName() == "a" && !hasAttr("data-video") && !hasAttr("data-embed")) {
        if (path.trim('/').isEmpty() && URI(url).query == null) return null
        val player = Regex("""^/(?:go|watch|embed|play|file|drive|download|e|v)(?:/|$)""").containsMatchIn(path)
        if (!player && !playText.containsMatchIn(text) && !resolution.containsMatchIn(text) &&
            text.part(1) == null && !(inEpisode && text.isNotBlank() && url.host() != base.host())) return null
    }
    val lang = if (isSub) firstAttr("label", "srclang", "data-lang")
        .ifBlank { text.ifBlank { "Unknown" } } else ""
    return Source(url, base, lang, resolution.find(text)?.value.orEmpty(), archive = archive)
}

private class Sources(val initialSeason: Int, private val pika: Boolean = false) {
    val groups = linkedMapOf<Part?, MutableList<Source>>()
    fun add(part: Part?, src: Source) {
        groups.getOrPut(part) { mutableListOf() }.add(src)
    }
    fun scan(content: Element, base: String) {
        var season = initialSeason
        var active: Part? = null
        fun mark(text: String) {
            if (text.length > 150) return
            if (resetText.containsMatchIn(text)) active = null
            text.seasonNumber()?.let {
                if (it != season || text.trim().startsWith("Season", true)) active = null
                season = it
            }
            text.part(season)?.let { active = it; season = it.season }
        }
        // Walk in document order. Reading the parent's full text for every link
        // incorrectly assigns all links in a shared container to its first episode.
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                if (node is TextNode) {
                    if ((node.parent() as? Element)?.closest("a") == null) mark(node.text())
                    return
                }
                if (node !is Element) return
                if (node.tagName() in setOf("h2","h3","h4","h5","h6","p","li","td","th","strong") &&
                    node.selectFirst("a,iframe,video") == null) mark(node.text())
                if (!node.`is`(mediaSelector)) return
                val label = node.text() + " " + node.firstAttr("title", "data-episode-title")
                val explicit = label.part(season) ?: node.attr("data-episode").toIntOrNull()?.let {
                    Part(node.attr("data-season").toIntOrNull() ?: season, it)
                }
                if (explicit != null) { active = explicit; season = explicit.season }
                val item = node.asSource(base, active != null, pika) ?: return
                val seasonPack = pika && explicit == null && (packLabel.containsMatchIn(label) ||
                    item.url.isPackPage() || item.archive && label.seasonNumber() != null)
                if (seasonPack) active = null
                add(active, item)
            }
            override fun tail(node: Node, depth: Int) = Unit
        }, content)
    }

    // Only use server IDs actually present in the public watch page.
    fun addPlayer(page: Page): Boolean {
        val info = page.objects.firstNotNullOfOrNull { it.optJSONObject("info") } ?: return false
        val servers = page.objects.firstOrNull { it.has("streamtape_res") || it.has("streamwish_res") }
        var added = false
        val keys = info.keys()
        while (keys.hasNext()) {
            val row = info.optJSONObject(keys.next()) ?: continue
            val file = row.string("name").replace('_', ' ')
            val part = file.part(initialSeason)
            if (part == null && info.length() > 1) continue
            // Some rows have a filename but neither streaming host. Retain the
            // episode number so a linked season ZIP can still cover this row.
            if (pika && part != null) groups.getOrPut(part) { mutableListOf() }
            if (servers == null || pika && file.endsWith(".zip", true)) continue
            for (key in listOf("streamtape_res", "streamwish_res")) {
                val id = row.string(key)
                if (!id.matches(Regex("[A-Za-z0-9_-]{3,100}"))) continue
                val prefix = servers.optJSONObject(key)?.string("link") ?: continue
                val url = page.url.resolveHttp(prefix + id) ?: continue
                if (!url.path().startsWith("/e/") || listOf("streamtape.com", "hglink.to", "streamwish.to",
                        "streamwish.com").none { url.on(it) }) continue
                add(part, Source(url, page.url, label = resolution.find(file)?.value.orEmpty()))
                added = true
            }
        }
        return added
    }
}

private val synopsis = Regex("""(?i)\b(?:story\s*line|synopsis|plot|overview|story so far)\b""")
private fun Element.description(doc: Document): String? {
    val heading = select("h2,h3,h4,h5,strong,b").firstOrNull { synopsis.containsMatchIn(it.text()) }
    val block = heading?.closest("h2,h3,h4,h5,p,div") ?: heading
    val after = block?.nextElementSiblings()?.takeWhile { it.tagName() !in setOf("h2","h3","h4") }
        ?.firstOrNull { it.text().length >= 35 }?.text()
    return after ?: selectFirst("[itemprop=description], .synopsis, .plot")?.text()
        ?: select("p").map { it.text() }.firstOrNull {
            it.length > 60 && !it.contains("download", true) && !it.contains("watch online", true)
        } ?: doc.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content")
}

internal typealias Extract = suspend (String, String, (SubtitleFile) -> Unit, (ExtractorLink) -> Unit) -> Boolean

abstract class KatWorldBaseProvider internal constructor(
    private val site: Site,
    private val http: Fetch = ::fetch,
    private val extract: Extract = { link, ref, subs, videos -> loadExtractor(link, ref, subs, videos) },
    private val readArchive: (String, String) -> PikaArchive = PikaArchive.Companion::read
) : MainAPI() {
    override var name = site.key
    override var mainUrl = site.home
    override var lang = "hi"
    // CloudStream filters individual providers by supportedTypes. Keep the adult
    // catalogue out of movie/series searches unless NSFW is selected.
    override val supportedTypes = if (site == Site.ADULT) setOf(TvType.NSFW)
        else setOf(site.movie, site.series, TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true
    override val mainPage = site.sections()

    @Volatile private var current: Endpoint? = null
    private val discovery = Mutex()
    private var unavailableUntil = 0L
    private val categoryRequests = Semaphore(4)
    private val uhdLock = Mutex()
    private val uhdPages = linkedMapOf<Int, Pair<Long, Listing>>()

    private suspend fun sitePage(start: String, owner: Site): Page =
        readPage(start, null, http) { url ->
            url.startsWith("https://") && (url.isPortal() || owner.accepts(url.host()))
        }

    private suspend fun <T : Any> request(
        use: suspend (Endpoint, Page?) -> T?
    ): T {
        val before = current
        if (before != null && before.expires > System.currentTimeMillis())
            attempt { use(before, null) }?.let { return it }

        return discovery.withLock {
            current?.takeIf { it !== before && it.expires > System.currentTimeMillis() }?.let {
                attempt { use(it, null) }?.let { result -> return@withLock result }
            }
            // Parallel home rows must not each retry an unavailable portal.
            if (System.currentTimeMillis() < unavailableUntil)
                throw ErrorLoadingException(name + " temporarily unavailable")
            var failure: Exception? = null
            var reachedCatalog = false
            val owners = if (site == Site.UHD) listOf(site, Site.HD) else listOf(site)
            for (owner in owners) {
                val portal = PORTAL + "?type=" + owner.key
                val candidates = mutableListOf(portal, owner.home + "/")
                if (owner == Site.PIKA) candidates.addAll(listOf("https://new.pikahd.co/", "https://www.pikahd.eu/"))
                if (before?.owner == owner) candidates.add(before.base + "/")
                val tried = mutableSetOf<String>()
                for (start in candidates) {
                    if (!tried.add(start)) continue
                    try {
                        var home = sitePage(start, owner)
                        if (home.url.isPortal()) {
                            val target = home.portalTarget(owner) ?: continue
                            home = sitePage(target, owner)
                        }
                        if (home.url.isPortal() || !owner.accepts(home.url.host())) continue
                        val root = home.url.origin()
                        tried.add(root + "/")
                        val svelte = home.data?.has("items") == true
                        if (!svelte && home.doc.selectFirst(cards + ", " + headings + ", a[rel=bookmark]") == null)
                            continue
                        val ttl = if (owner == site && start == portal) 30 * 60_000L else 5 * 60_000L
                        reachedCatalog = true
                        val endpoint = Endpoint(root, svelte, owner, System.currentTimeMillis() + ttl,
                            home.categoryPaths())
                        val result = use(endpoint, home) ?: continue
                        mainUrl = root
                        current = endpoint
                        return@withLock result
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure = e
                    }
                }
            }
            if (!reachedCatalog) unavailableUntil = System.currentTimeMillis() + 15_000L
            throw ErrorLoadingException(name + " unavailable. " + (failure?.message ?: "No valid catalog returned."))
        }
    }

    private fun Post.response(): SearchResponse {
        val series = seriesPattern.containsMatchIn(raw) || categories.any { it.startsWith("tv-series") } ||
            (site == Site.ADULT && "series" in categories) || raw.part(1) != null
        val title = clean(raw)
        val date = yearPattern.find(raw)?.value?.toIntOrNull()
        val result = when {
            series && site == Site.PIKA -> newAnimeSearchResponse(title, url, site.series) { year = date }
            series -> newTvSeriesSearchResponse(title, url, site.series) { year = date }
            else -> newMovieSearchResponse(title, url, site.movie) { year = date }
        }
        result.posterUrl = poster
        result.posterHeaders = mapOf("Referer" to url.origin() + "/")
        result.quality = quality(raw)
        return result
    }

    private suspend fun browse(query: String?, number: Int): Listing = request { endpoint, home ->
        val target = endpoint.route(site, query, number) ?: return@request null
        val page = if (home != null && target == endpoint.base + "/") home else sitePage(target, endpoint.owner)
        if (!endpoint.owner.accepts(page.url.host())) return@request null
        val listing = page.listing(endpoint.owner, number) ?: return@request null
        if (site != Site.UHD || endpoint.owner != Site.HD || query == null) return@request listing
        // The category endpoint ignores q. Search globally and keep only tagged 4K titles.
        listing.copy(posts = listing.posts.filter { uhd.containsMatchIn(it.raw + " " + it.categories) })
    }

    private suspend fun category(section: String, number: Int): Listing? {
        // Discover the site once. A missing category should not trigger a domain change.
        val endpoint = request { resolved, _ -> resolved }
        val target = endpoint.route(site, null, number, section) ?: return null
        val result = categoryRequests.withPermit { sitePage(target, endpoint.owner) }
        if (!endpoint.owner.accepts(result.url.host()) ||
            result.url.path().trim('/') != target.path().trim('/')) return null
        val listing = result.listing(endpoint.owner, number) ?: return null
        // A few feeds cross-list English-only dubs or movies in a series row.
        if (section == "hindi-webseries") return listing.copy(posts = listing.posts.filterNot {
            it.raw.contains("Full Movie", ignoreCase = true)
        })
        if (section.endsWith("-in-hindi") || section.endsWith("hindi-dubbed"))
            return listing.copy(posts = listing.posts.filterNot {
                it.raw.contains("English Dubbed", true) && !it.raw.contains("Hindi", true)
            })
        return listing
    }

    private suspend fun uhdSection(section: String, number: Int): Listing {
        // The fallback site only exposes one UHD feed. Share it across the 4K
        // rows so they cannot accidentally show the site's regular HD catalog.
        val listing = uhdLock.withLock {
            val cached = uhdPages[number]
            if (cached != null && cached.first > System.currentTimeMillis()) cached.second
            else {
                val fresh = browse(null, number)
                uhdPages[number] = (System.currentTimeMillis() + 60_000L) to fresh
                if (uhdPages.size > 4) uhdPages.remove(uhdPages.keys.first())
                fresh
            }
        }
        if (section.isEmpty()) return listing
        return listing.copy(posts = listing.posts.filter { post ->
            section in post.categories || (section == "hindi-dubbed" && post.raw.contains("Hindi Dubbed", true))
        })
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val number = page.coerceAtLeast(1)
        val section = request.data
        val result = when {
            site == Site.UHD -> uhdSection(section, number)
            section.isEmpty() -> browse(null, number)
            else -> attempt { category(section, number) } ?: Listing(emptyList(), false)
        }
        return newHomePageResponse(request.name, result.posts.map { it.response() }, result.next && result.posts.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> = search(query, 1).items
    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (query.isBlank()) return newSearchResponseList(emptyList(), false)
        val result = browse(query.trim(), page.coerceAtLeast(1))
        return newSearchResponseList(result.posts.map { it.response() }, result.next)
    }

    private suspend fun details(url: String): Page {
        val safe = mainUrl.resolveHttp(url) ?: throw ErrorLoadingException("Invalid post URL")
        val path = safe.removePrefix(safe.origin())
        return request { endpoint, _ ->
            val page = sitePage(endpoint.base + path, endpoint.owner)
            if (page.url.isPortal() || (page.data?.string("post_content").isNullOrBlank() &&
                    page.doc.selectFirst(".entry-content,.post-content,.single-content,article h1,main h1") == null))
                null else page
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val page = details(url)
        val doc = page.doc
        val base = page.url
        val html = page.data?.string("post_content").orEmpty()
        val content = if (html.isNotBlank()) Jsoup.parseBodyFragment(html, base).body()
            else doc.selectFirst(".entry-content,.post-content,.single-content,[itemprop=articleBody]")
                ?: doc.selectFirst("article, main") ?: return null
        val raw = Parser.unescapeEntities(page.meta?.string("post_title").orEmpty().ifBlank {
            doc.selectFirst("h1.entry-title,h1.post-title,article h1,h1,h2.entry-title")?.text()
                ?: doc.selectFirst("meta[property=og:title]")?.attr("content") ?: doc.title()
        }, false)
        if (raw.isBlank()) return null
        val title = clean(raw)
        val image = base.resolveHttp(page.meta?.string("thumbnail_image").orEmpty())
            ?: base.resolveHttp(doc.selectFirst("meta[property=og:image],meta[name=twitter:image]")?.attr("content").orEmpty())
            ?: doc.selectFirst(".post-thumbnail img, img.wp-post-image")?.poster(base)
            ?: content.select("img").firstNotNullOfOrNull { it.poster(base) }
        val summary = content.description(doc)
        val genres = content.select("li, p").map { it.text() }.firstOrNull { it.startsWith("Genre", true) && ':' in it }
            ?.substringAfter(':')?.split(',', '|')?.map { it.trim() }?.filter { it.length in 2..35 }?.take(8)
        val pika = site == Site.PIKA
        val sources = Sources(raw.seasonNumber() ?: 1, pika)
        sources.scan(content, base)
        val common = sources.groups[null].orEmpty().distinctBy { it.url to it.sub }
        val expanded = mutableSetOf<String>()
        val players = common.filter { it.url.on("kmhd.me") && !it.archive &&
            (it.url.path().trimEnd('/') == "/play" || (pika && it.url.isPackPage())) }
        for (watch in if (pika) players else players.take(2)) {
            val player = attempt { readPage(watch.url, base, http) { it.on("kmhd.me") && it.startsWith("https://") } }
            if (player != null && sources.addPlayer(player)) expanded.add(watch.url)
        }
        val sharedSubs = common.filter { it.sub.isNotEmpty() }
        val packs = common.filter { it.archive }
        val series = seriesPattern.containsMatchIn(raw)
        // If mirrors describe the season, leave every archive untouched until
        // the user picks an episode whose mirrors fail. ZIP-only posts need an index.
        if (packs.isNotEmpty() && sources.groups.keys.none { it != null } &&
            expanded.isEmpty() && series) {
            for (pack in packs) {
                val entries = attempt { withContext(Dispatchers.IO) {
                    readArchive(pack.url, pack.ref).parts(sources.initialSeason)
                } }.orEmpty()
                for (part in entries) sources.groups.getOrPut(part) { mutableListOf() }
            }
        }
        val episodes = sources.groups.keys.filterNotNull().sortedWith(compareBy({ it.season }, { it.episode }))
            .mapNotNull { part ->
                val own = sources.groups[part].orEmpty()
                val links = if (pika) {
                    own.map { it.copy(target = part) } + packs.map { it.copy(target = part, pack = true) }
                } else own
                val payload = (links + sharedSubs).encode()
                if (payload.isBlank()) return@mapNotNull null
                newEpisode(url = payload, fix = false, initializer = {
                    name = "Episode " + part.episode
                    episode = part.episode
                    season = part.season
                })
            }
        val standalone = sources.groups[null].orEmpty().filterNot {
            it.url in expanded || (it.archive && series)
        }
        val result: LoadResponse = if (episodes.isNotEmpty() || series) {
            val parts = episodes.ifEmpty {
                val data = standalone.encode()
                if (data.isBlank()) emptyList() else listOf(newEpisode(url = data, fix = false, initializer = {
                    name = "Season " + sources.initialSeason
                    season = sources.initialSeason
                }))
            }
            if (site == Site.PIKA) newAnimeLoadResponse(title, base, TvType.Anime) {
                addEpisodes(if (raw.contains("dub", true)) DubStatus.Dubbed else DubStatus.Subbed, parts)
            } else newTvSeriesLoadResponse(title, base, site.series, parts)
        } else {
            val data = standalone.encode()
            newMovieLoadResponse(title, base, site.movie, data)
        }
        result.posterUrl = image
        result.posterHeaders = mapOf("Referer" to base.origin() + "/")
        result.plot = summary
        result.year = yearPattern.find(raw)?.value?.toIntOrNull()
        result.tags = genres
        return result
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit
    ): Boolean {
        val videos = Collections.synchronizedSet(mutableSetOf<String>())
        val archives = Collections.synchronizedMap(linkedMapOf<String, Source>())
        val pika = site == Site.PIKA
        val captions = Collections.synchronizedSet(mutableSetOf<Pair<String, String>>())
        val visited = mutableSetOf<String>()
        val subtitle: (SubtitleFile) -> Unit = { sub ->
            if (sub.url.isNotBlank() && captions.add(sub.url to sub.lang.lowercase())) subtitleCallback(sub)
        }
        suspend fun resolve(item: Source, depth: Int) {
            val link = if (pika) item.url.playerUrl() else item.url
            if (site != Site.ADULT && Site.ADULT.accepts(link.host())) return
            val path = link.path()
            if (item.sub.isNotEmpty() || caption.containsMatchIn(path)) {
                subtitle(newSubtitleFile(item.sub.ifEmpty { "Unknown" }, link) {
                    headers = mapOf("Referer" to item.ref)
                })
                return
            }
            if (depth > 2 || visited.size >= 32 || !visited.add(link)) return
            if (pika && (item.archive || link.isZip())) {
                archives[link] = item
                return
            }
            val emit: (ExtractorLink) -> Unit = { stream ->
                val url = stream.url
                if (pika && attempt { url.isZip() } == true) {
                    archives[url] = item.copy(url = url, ref = stream.referer.ifBlank { item.ref })
                } else if (url.isNotBlank() && videos.add(url)) callback(stream)
            }
            if (video.containsMatchIn(path)) {
                val type = when {
                    path.endsWith(".m3u8") -> ExtractorLinkType.M3U8
                    path.endsWith(".mpd") -> ExtractorLinkType.DASH
                    else -> ExtractorLinkType.VIDEO
                }
                emit(newExtractorLink(name, name, link, type) {
                    referer = item.ref
                    quality = getQualityFromName(item.label.ifBlank { resolution.find(path)?.value })
                })
                return
            }
            val count = videos.size
            attempt { extract(link, item.ref, subtitle, emit) }
            // Cloudstream's Hglink extractor chooses one mirror at random per call.
            // Retry only this rotating host, and only while no mirror has produced video.
            if (link.on("hglink.to") && videos.isEmpty()) {
                repeat(2) {
                    if (videos.isEmpty()) attempt { extract(link, item.ref, subtitle, emit) }
                }
            }
            if (videos.size != count || depth == 2) return
            // Inspect only known wrappers, never invent streams from download buttons.
            if (!(Site.values().any { it.accepts(link.host()) } || link.on("kmhd.me"))) return
            val wrapper = attempt {
                readPage(link, item.ref, http) { u ->
                    u.startsWith("https://") && (Site.values().any { (it != Site.ADULT || site == it) && it.accepts(u.host()) } ||
                        u.on("kmhd.me") || u.on("vidxone.com"))
                }
            } ?: return
            if (wrapper.url.path().startsWith("/locked")) return
            val inner = Sources(item.target?.season ?: 1, pika)
            inner.addPlayer(wrapper)
            val archiveSelector = if (pika) ",a[href*=.zip]" else ""
            wrapper.doc.select("video[src],video source,track[src],iframe[src],iframe[data-src],a[data-video],a[data-embed],.server a[href],a.download[href]" + archiveSelector)
                .forEach { it.asSource(wrapper.url, false, pika)?.let { src -> inner.add(null, src) } }
            val nested = inner.groups[item.target].orEmpty() +
                if (item.target != null) inner.groups[null].orEmpty() else emptyList()
            for (source in nested.take(12)) attempt { resolve(source.copy(target = item.target), depth + 1) }
        }
        val items = decode(data, mainUrl).sortedBy {
            when {
                it.sub.isNotBlank() || video.containsMatchIn(it.url.path()) -> 0
                it.url.on("streamtape.com") || it.url.on("hglink.to") -> 1
                it.url.on("kmhd.me") && it.url.path().startsWith("/file/") -> 3
                else -> 2
            }
        }
        for (item in items) {
            if (videos.isNotEmpty() && item.url.on("kmhd.me") && item.url.path().startsWith("/file/")) continue
            attempt { resolve(item, 0) }
        }
        if (pika && videos.isEmpty() && !isCasting) {
            for (archive in archives.values.toList()) {
                val local = attempt { withContext(Dispatchers.IO) {
                    val zip = readArchive(archive.url, archive.ref)
                    zip.open(archive.target, archive.pack)?.let { PikaStream.serve(it) }
                } } ?: continue
                callback(newExtractorLink(name, "$name • ZIP", local, ExtractorLinkType.VIDEO) {
                    quality = getQualityFromName(archive.label)
                })
                return true
            }
        }
        return videos.isNotEmpty()
    }
}
