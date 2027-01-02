package com.scythe.anipm

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AniPMPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("Ani.pm", "ani.pm", "/", "/search?q=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
