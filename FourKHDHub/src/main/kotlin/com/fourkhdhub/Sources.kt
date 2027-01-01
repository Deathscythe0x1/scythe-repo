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

        private val size = Regex("""(?i)(\d+(?:\.\d+)?)\s*(GB|MB)\b""")

        fun from(title: String, url: String, badges: String = ""): Source {
            val height = resolution.find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val mb = size.find(badges)?.groupValues?.let {
                (it[1].toDouble() * if (it[2].equals("GB", true)) 1024 else 1).toInt()
            } ?: 100_000
            // Prefer compact UHD encodes and hardware-friendly AVC for HD.
            val penalty = when {
                title.contains("REMUX", true) -> 500_000
                title.contains("AV1", true) -> 400_000
                height <= 1080 && !avc.containsMatchIn(title) -> 200_000
                else -> 0
            }
            return Source(height, penalty + mb, url)
        }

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
    private val playable: (String) -> Boolean = Playback::playable,
    private val report: (String) -> Unit = {}
) {
    suspend fun load(data: String, casting: Boolean = false, emit: suspend (Stream) -> Unit): Boolean = withContext(Dispatchers.IO) {
        val sources = data.lines().mapNotNull(Source::parse).distinctBy { it.url }
            .sortedWith(compareBy<Source> { it.quality != 1080 }.thenBy { it.priority }.thenByDescending { it.quality })
        val seen = mutableSetOf<String>()
        val resolutions = mutableSetOf<Int>()
        for (source in sources) {
            // Each redirect has its own countdown. Skip duplicate encodes after a verified result.
            if (source.quality in resolutions) continue
            val streams = try {
                resolve(source, seen, casting)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                report("Source failed: ${error.javaClass.simpleName}")
                emptyList()
            }
            for (stream in streams) {
                if (!seen.add(stream.url)) continue
                resolutions.add(source.quality)
                emit(stream)
            }
        }
        seen.isNotEmpty()
    }

    private suspend fun resolve(source: Source, seen: Set<String>, casting: Boolean): List<Stream> {
        report("Resolving ${source.quality}p")
        val hub = redirect(source.url) ?: return failed("Redirect timed out")
        val host = fetch(hub)
        val page = Playback.serverPage(host) ?: return failed("Missing host download button")
        val candidates = Playback.streams(fetch(page))
        if (candidates.isEmpty()) return failed("No supported mirrors")
        val results = mutableListOf<Stream>()
        val preferTBox = source.quality >= 2160 && !casting
        for (candidate in candidates.sortedBy { preferTBox && it.server != "TBox" }) {
            if (candidate.url in seen) continue
            try {
                if (playable(candidate.url)) {
                    results.add(candidate)
                } else if (candidate.server == "TBox" && !casting) {
                    val archive = ArchiveVideo.inspect(java.net.URL(candidate.url)) ?: continue
                    val local = LocalVideo.open(archive) ?: continue
                    report("Verified TBox video with range support")
                    results.add(candidate.copy(url = local, server = "TBox • on device"))
                } else {
                    report("${candidate.server} did not return video")
                }
            } catch (_: java.io.IOException) {
                report("${candidate.server} unavailable")
            }
            // A small initial probe can pass even when the player later gets HTTP 403.
            // Keep a second independent mirror for both HD and UHD where available.
            if (results.size >= 2) break
        }
        return results
    }

    private fun failed(reason: String): List<Stream> {
        report(reason)
        return emptyList()
    }
}
