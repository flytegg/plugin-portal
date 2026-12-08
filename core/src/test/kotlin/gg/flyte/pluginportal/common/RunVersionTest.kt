package gg.flyte.pluginportal.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RunVersionTest {
    @Test
    fun `a fresh install does not show what's new`() {
        assertNull(Config.previousRunVersion(stored = null, current = "4.0.0", ranBefore = false))
    }

    @Test
    fun `an earlier run without a stored version counts as an upgrade`() {
        assertEquals("an earlier version", Config.previousRunVersion(stored = null, current = "4.0.0", ranBefore = true))
    }

    @Test
    fun `a stored version shows once until the version changes`() {
        assertEquals("4.0.0-beta.2", Config.previousRunVersion(stored = "4.0.0-beta.2", current = "4.0.0", ranBefore = true))
        assertNull(Config.previousRunVersion(stored = "4.0.0", current = "4.0.0", ranBefore = true))
    }
}
