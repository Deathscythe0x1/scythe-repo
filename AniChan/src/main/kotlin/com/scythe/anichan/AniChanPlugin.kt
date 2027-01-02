package com.scythe.anichan

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AniChanPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("AniChan", "anichan.to", "/", "/search?q=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
