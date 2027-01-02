package com.scythe.animepahe

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimePahePlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("AnimePahe", "animepahe.pw", "/", "/anime")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
