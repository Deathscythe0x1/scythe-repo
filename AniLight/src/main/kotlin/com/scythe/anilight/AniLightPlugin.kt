package com.scythe.anilight

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AniLightPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("AniLight", "anilight.live", "/", "/search?q=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
