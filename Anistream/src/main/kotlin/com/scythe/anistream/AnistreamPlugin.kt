package com.scythe.anistream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnistreamPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("Anistream", "anistream.one", "/home", "/search?q=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
