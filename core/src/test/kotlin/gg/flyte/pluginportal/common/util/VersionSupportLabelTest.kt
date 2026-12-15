package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.v4.V4Resolve
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VersionSupportLabelTest {
    private fun hover(pick: String): String {
        val answer = GSON_COMPACT.fromJson(
            """{"reason":"newest stable build for paper, likely works on 26.4","pick":$pick}""",
            V4Resolve::class.java,
        )
        return PlainTextComponentSerializer.plainText().serialize(versionTooltip(answer))
    }

    @Test
    fun `newest-first releases span numbering schemes and Folia is listed`() {
        val text = hover("""{"minecraftVersions":["26.3","26.2","1.21.11","1.18.2"],"servers":["paper","folia"]}""")
        assertTrue("1.18.2 - 26.3" in text)
        assertTrue("Folia: Yes" in text)
        assertTrue("26.4" in text)
        assertTrue(text.lines().all { it.length <= 48 })
    }

    @Test
    fun `a single release has no range and a known server list can exclude Folia`() {
        val text = hover("""{"minecraftVersions":["1.21.11"],"servers":["paper"]}""")
        assertTrue("1.21.11" in text)
        assertFalse(" - " in text)
        assertTrue("Folia: No" in text)
    }

    @Test
    fun `proxies fall back to server types and unknown support is omitted`() {
        val proxy = hover("""{"minecraftVersions":[],"servers":["velocity"]}""")
        assertTrue("velocity" in proxy)
        assertFalse("Folia" in proxy)
        val noServers = hover("""{"minecraftVersions":["1.21.11","1.21.9"],"servers":[]}""")
        assertTrue("1.21.9 - 1.21.11" in noServers)
        assertFalse("Folia" in noServers)
        assertFalse("Supports" in hover("""{"minecraftVersions":[],"servers":[]}"""))
        assertEquals(hover("{}"), hover("""{"minecraftVersions":[],"servers":[]}"""))
    }
}
