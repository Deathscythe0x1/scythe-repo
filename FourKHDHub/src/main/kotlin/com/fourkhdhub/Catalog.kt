package com.fourkhdhub

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal data class Card(val title: String, val url: String, val poster: String?, val year: Int?)
internal data class Numbering(val season: Int, val episode: Int)

internal object Catalog {
    // NiceResponse.document omits the base URI, so absUrl would drop relative title links.
    fun parsePage(html: String, responseUrl: String): Document = Jsoup.parse(html, responseUrl)

    private val yearPattern = Regex("""\b(?:19|20)\d{2}\b""")
    private val numbering = Regex("""(?i)S(\d+)[ ._-]*E(\d+)""")
    private val digits = Regex("""\d+""")
    private fun Element.number(selector: String) =
        digits.find(select(selector).text())?.value?.toIntOrNull()

    fun year(text: String) = yearPattern.find(text)?.value?.toIntOrNull()

    fun cards(doc: Document) = doc.select("a.movie-card[href]").mapNotNull { card ->
        val title = card.select(".movie-card-title").text()
        val url = card.absUrl("href")
        if (title.isBlank() || url.isBlank()) return@mapNotNull null
        val image = card.selectFirst("img")
        val poster = image?.absUrl("data-src").orEmpty().ifBlank { image?.absUrl("src") }
        Card(title, url, poster, year(card.select(".movie-card-meta").text()))
    }.distinctBy { it.url }

    fun movieLinks(doc: Document) = doc.select(".download-item").flatMap { links(it) }.distinct()

    private fun links(element: Element): List<String> {
        val title = element.select(".file-title, .episode-file-title").text()
        val badges = element.select(".badge-size, .download-header .badge").text()
        return element.select("a[href]").filter {
            it.text().contains("HubCloud", true) || it.absUrl("href").startsWith("https://hubcloud.")
        }.map { it.absUrl("href") }.filter { it.startsWith("https://") }.map {
            Source.from(title, it, badges).encode()
        }.distinct()
    }

    fun episodes(doc: Document): Map<Numbering, List<String>> {
        val groups = mutableMapOf<Numbering, MutableSet<String>>()
        for (file in doc.select(".episode-download-item")) {
            val match = numbering.find(file.select(".episode-file-title").text())
            val season = match?.groupValues?.get(1)?.toIntOrNull()
                ?: file.closest(".episode-item")?.number(".episode-number") ?: continue
            val episode = match?.groupValues?.get(2)?.toIntOrNull()
                ?: file.number(".badge-psa") ?: continue
            val urls = links(file)
            if (urls.isNotEmpty()) groups.getOrPut(Numbering(season, episode)) { linkedSetOf() }.addAll(urls)
        }
        return groups.toSortedMap(compareBy(Numbering::season, Numbering::episode))
            .mapValues { it.value.toList() }
    }
}
