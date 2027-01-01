package com.fourkhdhub

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogTest {
    @Test fun compact4kEpisodeWinsEvenWhenListedLast() {
        fun item(size: String, id: String) = """
            <div class="episode-download-item">
              <div class="episode-file-title">Example S01E01 2160p HEVC</div>
              <span class="badge-size">$size</span>
              <a href="https://hubcloud.mov/drive/$id">HubCloud</a>
            </div>
        """
        val doc = Jsoup.parse(item("8.17 GB", "large") + item("2.54 GB", "compact"))
        val first = Catalog.episodes(doc).getValue(Numbering(1, 1))
            .mapNotNull(Source::parse).minBy { it.priority }
        assertEquals("https://hubcloud.mov/drive/compact", first.url)
        assertEquals(2160, first.quality)
    }

    @Test fun relativeTitlesSurviveCloudStreamResponseParsing() {
        val html = """<a href="/dark-series-1/" class="movie-card"><span class="movie-card-title">Dark</span></a>"""
        assertEquals(emptyList<Card>(), Catalog.cards(Jsoup.parse(html)))
        val page = Catalog.parsePage(html, "https://4khdhub.lol/category/series/?pagex=1")
        assertEquals("https://4khdhub.lol/dark-series-1/", Catalog.cards(page).single().url)
    }

    @Test fun cardsResolveRelativeLinksAndSkipDuplicates() {
        val card = """
            <a class="movie-card" href="/example-series-1/">
              <img src="/poster.jpg"><h3 class="movie-card-title">Example</h3>
              <p class="movie-card-meta">2024 • S01</p>
            </a>
        """
        val doc = Jsoup.parse(card + card, "https://example.org/")
        assertEquals(Card("Example", "https://example.org/example-series-1/",
            "https://example.org/poster.jpg", 2024), Catalog.cards(doc).single())
    }

    @Test fun variantsStayWithTheirEpisodeAndPacksAreExcluded() {
        fun file(title: String, id: Int) = """
            <div class="episode-download-item">
              <div class="episode-file-title">$title</div>
              <span class="badge-psa">Episode-03</span>
              <a href="https://example.org/$id">Download HubCloud</a>
              <a href="https://example.org/other">HubDrive</a>
            </div>
        """
        val doc = Jsoup.parse("""
            <div class="download-item"><a href="https://example.org/pack">HubCloud</a></div>
            <div class="episode-item"><div class="episode-number">S02</div>
              ${file("Episode", 3)}
              ${file("S01E03 1080p", 1)}
              ${file("S01E03 1080p", 1)}
              ${file("S01E03 2160p", 2)}
            </div>
        """)
        val result = Catalog.episodes(doc).mapValues { (_, links) -> links.map { it.substringAfterLast('|') } }
        assertEquals(listOf(Numbering(1, 3), Numbering(2, 3)), result.keys.toList())
        assertEquals(listOf("https://example.org/1", "https://example.org/2"), result[Numbering(1, 3)])
        assertEquals(listOf("https://example.org/3"), result[Numbering(2, 3)])
    }
}
