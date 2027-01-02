package com.scythe.mkissa

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MKissaPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("MKissa", "mkissa.to", "/anime?tr=sub", "/search/anime?query=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
