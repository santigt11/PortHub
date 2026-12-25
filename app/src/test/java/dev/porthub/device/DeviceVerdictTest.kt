package dev.porthub.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceVerdictTest {
    private fun of(meets: Int, limited: Int = 0, blocked: Int = 0) =
        DeviceVerdict.of(List(meets) { Fit.MEETS } + List(limited) { Fit.LIMITED } + List(blocked) { Fit.BLOCKED })

    @Test fun `says most when a few don't fit, and how many`() {
        val v = of(80, limited = 2, blocked = 1)
        assertEquals("Your device suits most games", v.title)
        assertEquals(listOf(83, 80, 2, 1), listOf(v.all, v.fine, v.doubtful, v.blocked))
        assertTrue(v.good)
    }

    @Test fun `is honest about a device that runs few`() {
        assertEquals("Your device suits some games", of(10, blocked = 30).title)
        assertFalse(of(10, blocked = 30).good)
        assertEquals("Your device suits every game", of(5).title)
    }

    @Test fun `ports that don't say what they need aren't counted against the device`() =
        assertEquals("Your device suits every game", DeviceVerdict.of(listOf(Fit.UNKNOWN, Fit.TESTED)).title)
}
