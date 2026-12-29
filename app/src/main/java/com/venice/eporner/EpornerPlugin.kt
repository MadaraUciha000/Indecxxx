package com.venice.eporner

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.BasePlugin

@CloudstreamPlugin
class EpornerPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(EpornerProvider())
    }
}