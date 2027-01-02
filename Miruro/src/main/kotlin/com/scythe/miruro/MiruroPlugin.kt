package com.scythe.miruro

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MiruroPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("Miruro", "miruro.cx", "/", "/search?query=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
