package com.animevilla

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class BackupTest {
    private val pack = BackupFile("Solo Leveling", Part(2, 1), true, 13, 12)

    @Test fun resolveOnlyCompleteRuns() {
        val absolute = (13..25).map { Part(2, it) }.reversed()
        assertEquals(Part(2, 13), pack.member(absolute))
        assertEquals(Part(2, 25), pack.copy(target = Part(2, 13)).member(absolute))
        assertEquals(Part(2, 1), pack.member((1..13).map { Part(2, it) }))
        assertNull(pack.member(absolute.drop(1)))
        assertNull(pack.member(absolute.drop(1) + Part(2, 26)))
        assertNull(pack.copy(previous = null).member(absolute))
        assertNull(pack.member(absolute.map { it.copy(season = 1) }))
    }

    @Test fun separateSeasonAndAbsoluteListingsOnTheSamePage() {
        fun row(tag: String) = "<div class=episode-download-item><b class=episode-file-title>Solo Leveling $tag 720p</b></div>"
        val doc = Jsoup.parse((1..12).joinToString("") { row("S01E$it Hindi") } +
            (1..13).joinToString("") { row("S02E$it Hindi") + row("S02E" + (it + 12)) } +
            row("S01E75") + """<div id=content-file1>Hindi
                <div class=file-title>Solo.Leveling.S02.720p.zip</div>
                <a href="https://hubcloud.mov/drive/pack">Download HubCloud</a></div>""")
        val fetch: Fetch = { _, _ -> doc }
        val backup = Backup(fetch, { it }, Resolver(fetch))
        assertEquals(pack, backup.candidates(doc, pack.title, pack.target, false).single().second)
        assertTrue(backup.candidates(doc, pack.title, pack.target, true).isEmpty())
    }

    @Test fun requireMatchingFile() {
        val file = pack.copy(pack = false)
        assertTrue(file.matches("Solo Leveling S02E01 1080p Hindi.mkv"))
        assertTrue(pack.matches("Solo.Leveling.S02.720p.WEB-DL.zip"))
        assertFalse(file.matches("Solo Leveling S02E10 1080p Hindi.mkv"))
        assertFalse(file.matches("Solo Leveling S01E01 1080p Hindi.mkv"))
        assertFalse(file.matches("Solo Leveling S02E01 1080p Japanese.mkv"))
        assertFalse(file.matches("Solo Leveling Recap S02E01 1080p Hindi.mkv"))
    }

    @Test fun cachedEpisodeUsesVerifiedBackupOnlyForExactSeries() = runBlocking {
        val page = "$SITE/anime/test/"
        val series = "$FOUR/solo-leveling-series-272/"
        val hub = "https://hubcloud.mov/drive/test"
        val server = "https://gamerxyt.com/hubcloud.php?id=test"
        val file = "Solo Leveling S02E01 1080p Hindi.mkv"
        val fetch: Fetch = { url, _ ->
            Jsoup.parse(when (url) {
                page -> "<h1>Solo Leveling Season 2 Hindi</h1>"
                "$FOUR/?s=Solo+Leveling&pagex=1" ->
                    "<a class=movie-card href='$series'><b class=movie-card-title>Solo Leveling</b></a>"
                series -> """<h1 class=page-title>Solo Leveling</h1>
                    <div class=episode-download-item><b class=episode-file-title>$file</b>
                    <a href="$hub">Download HubCloud</a></div>"""
                hub -> "<title>$file</title><a href='$server'>Download</a>"
                server -> "<a class=btn href='https://files.example.workers.dev/test'>Download File</a>"
                else -> throw AssertionError(url)
            }, url)
        }
        val backup = Backup(fetch, { it }, Resolver(fetch) { true })
        val data = JSONObject().put("page", page).put("season", 2).put("episode", 1)
        assertEquals("4KHDHub • Download", backup.resolve(data, false).single().name)
        assertTrue(backup.resolve(data.put("episode", 2), false).isEmpty())
        assertTrue(backup.resolve(data.put("season", 1), false).isEmpty())
        data.remove("episode")
        assertTrue(backup.resolve(data, false).isEmpty())
    }
}
