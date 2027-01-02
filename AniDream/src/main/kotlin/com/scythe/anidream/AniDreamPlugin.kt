package com.scythe.anidream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AniDreamPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("AniDream", "anidream.to", "/", "/browse?q=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
