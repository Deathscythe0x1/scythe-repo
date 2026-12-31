package com.fourkhdhub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.nodes.Document
import java.util.concurrent.CancellationException

internal data class Source(val quality: Int, val priority: Int, val url: String) {
    fun encode() = "$quality|$priority|$url"

    companion object {
        private val resolution = Regex("""(?i)(\d{3,4})p""")
        private val avc = Regex("""(?i)(?:x264|h\.?264|AVC)""")

        fun from(title: String, url: String) = Source(
            resolution.find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            if (avc.containsMatchIn(title)) 0 else 1, url
        )

        // Version 1 saved bare URLs in CloudStream's episode cache.
        fun parse(line: String): Source? {
            val fields = line.split('|', limit = 3)
            val url = fields.last()
            if (!Playback.isRedirect(url) && !Playback.isHub(url)) return null
            return when (fields.size) {
                1 -> Source(0, 1, url)
                3 -> Source(fields[0].toIntOrNull() ?: return null, fields[1].toIntOrNull() ?: return null, url)
                else -> null
            }
        }
    }
}

internal class Sources(
    private val redirect: suspend (String) -> String?,
    private val fetch: suspend (String) -> Document,
    private val playable: (String) -> Boolean = Playback::playable
) {
    suspend fun load(data: String, emit: suspend (Stream) -> Unit): Boolean = withContext(Dispatchers.IO) {
        val sources = data.lines().mapNotNull(Source::parse).distinctBy { it.url }
            .sortedWith(compareBy<Source> { it.quality != 1080 }.thenBy { it.priority }.thenByDescending { it.quality })
        val seen = mutableSetOf<String>()
        val resolutions = mutableSetOf<Int>()
        for (source in sources) {
            // Each redirect has its own countdown. Skip duplicate encodes after a verified result.
            if (source.quality in resolutions) continue
            val stream = try {
                val hub = redirect(source.url) ?: continue
                val page = Playback.serverPage(fetch(hub)) ?: continue
                Playback.streams(fetch(page)).firstOrNull { it.url !in seen && playable(it.url) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } ?: continue
            seen.add(stream.url)
            resolutions.add(source.quality)
            emit(stream)
        }
        seen.isNotEmpty()
    }
}
