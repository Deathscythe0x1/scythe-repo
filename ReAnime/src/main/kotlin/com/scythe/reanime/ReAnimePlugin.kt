package com.scythe.reanime

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ReAnimePlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("Re:ANIME", "reanime.cz", "/home", "/search?q=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
