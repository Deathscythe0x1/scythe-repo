package com.scythe.nekowatch

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class NekoWatchPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("NekoWatch", "nekowatch.xyz", "/", "/search?q=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
