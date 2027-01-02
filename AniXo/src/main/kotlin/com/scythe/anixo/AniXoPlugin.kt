package com.scythe.anixo

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AniXoPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("AniXo", "anixo.live", "/", "/search?q=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
