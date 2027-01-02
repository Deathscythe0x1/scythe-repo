package com.scythe.gotaku

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class GotakuPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("Gotaku", "gotaku.to", "/", "/search?keyword=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
