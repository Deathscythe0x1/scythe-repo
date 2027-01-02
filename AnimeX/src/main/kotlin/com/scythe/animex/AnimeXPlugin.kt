package com.scythe.animex

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimeXPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("AnimeX", "animex.one", "/home", "/catalog?search=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
