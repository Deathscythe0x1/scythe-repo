package com.scythe.meguanimes

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MeguAnimesPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("MeguAnimes", "meguanime.com", "/home", "/search/")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
