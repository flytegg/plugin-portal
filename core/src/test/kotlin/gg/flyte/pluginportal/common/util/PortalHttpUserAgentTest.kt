package gg.flyte.pluginportal.common.util

import kotlin.test.Test
import kotlin.test.assertEquals

class PortalHttpUserAgentTest {
    @Test
    fun `every request names Plugin Portal once, and a caller can replace it`() {
        val previous = PortalHttp.userAgent
        try {
            PortalHttp.userAgent = { "PluginPortal/4.0.0 (paper 26.3)" }
            val plain = PortalHttp.request("https://api.pluginportal.link/plugins/x").build()
            assertEquals(listOf("PluginPortal/4.0.0 (paper 26.3)"), plain.headers().allValues("User-Agent"))

            val replaced = PortalHttp.request("https://example.com/").setHeader("User-Agent", "PluginPortal/1.0").build()
            assertEquals(listOf("PluginPortal/1.0"), replaced.headers().allValues("User-Agent"))
        } finally {
            PortalHttp.userAgent = previous
        }
    }
}
