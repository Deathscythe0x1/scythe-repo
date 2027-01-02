package com.scythe.anivault

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AniVaultPlugin : Plugin() {
    override fun load(context: Context) {
        val site = Site("AniVault", "anivault.tv", "/home", "/filter?keyword=")
        registerMainAPI(SiteProvider(site, SiteBrowser(context.applicationContext, site)))
    }
}
