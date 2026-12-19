package gg.flyte.pluginportal.common.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OnboardingSummaryTest {
    private fun console(tracked: Int, unrecognized: Int, updates: Int?, premium: Boolean = false) =
        onboardingLines(OnboardingSummary(tracked, unrecognized, updates), "/pp", premium).joinToString("\n")

    @Test
    fun `says how many were recognized, how many were not, and how many have updates`() {
        val text = console(tracked = 7, unrecognized = 4, updates = 3)
        assertTrue("7 of your 11" in text, text)
        assertTrue("4 weren't" in text, text)
        assertTrue("3 tracked plugins have updates" in text, text)
    }

    @Test
    fun `points to the command that shows or applies updates`() {
        assertTrue("/pp list --outdated" in console(7, 4, 3, premium = false))
        assertTrue("/pp updateAll" in console(7, 4, 3, premium = true))
    }

    @Test
    fun `no updates points to the list`() {
        assertTrue("/pp list" in console(2, 0, 0))
    }

    @Test
    fun `nothing recognized points to install`() {
        val text = console(0, 5, null)
        assertTrue("5 plugins" in text, text)
        assertTrue("/pp install" in text, text)
    }

    @Test
    fun `a failed update check leaves out the update line`() {
        assertEquals(1, onboardingLines(OnboardingSummary(3, 1, null), "/pp", false).size)
    }

    @Test
    fun `an empty plugins folder says nothing`() {
        assertTrue(onboardingLines(OnboardingSummary(0, 0, null), "/pp", false).isEmpty())
        assertNull(onboardingNotice(OnboardingSummary(0, 0, null), "/pp", false))
    }
}
