package com.scythe.anisuge

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AniSugePlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("AniSuge", "anisuge.tv", "/home", "/filter?keyword=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
