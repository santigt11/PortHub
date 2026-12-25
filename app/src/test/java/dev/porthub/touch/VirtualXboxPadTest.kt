package dev.porthub.touch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The canonical Xbox pad state: one publication, clamped, copied, sequenced. */
class VirtualXboxPadTest {
    @Before fun reset() { VirtualXboxPad.clear() }

    @Test fun publishClampsAndMasks() {
        VirtualXboxPad.publish((1 shl 9) or (1 shl 15), floatArrayOf(2f, -2f, Float.NaN, 0.5f, 2f, -1f))
        val s = VirtualXboxPad.snapshot()
        assertTrue(s.connected)
        assertEquals(1 shl 9, s.buttons)
        assertEquals(1f, s.axes[0], 0f)
        assertEquals(-1f, s.axes[1], 0f)
        assertEquals(0f, s.axes[2], 0f)
        assertEquals(0.5f, s.axes[3], 0f)
        assertEquals(1f, s.axes[4], 0f)
        assertEquals(0f, s.axes[5], 0f)
    }

    @Test fun snapshotIsACopyAndGettersAgree() {
        VirtualXboxPad.publish(0b101, floatArrayOf(0.25f, 0f, 0f, 0f, 0.75f, 0f))
        val s = VirtualXboxPad.snapshot()
        s.axes[0] = 99f
        assertEquals(0.25f, VirtualXboxPad.axis(0), 0f)
        assertEquals(0b101, VirtualXboxPad.buttons())
        assertEquals(0.75f, VirtualXboxPad.axis(4), 0f)
        assertEquals(0f, VirtualXboxPad.axis(9), 0f)
        assertTrue(VirtualXboxPad.connected())
    }

    @Test fun sequenceBumpsAndClearDisconnects() {
        val a = VirtualXboxPad.sequence()
        VirtualXboxPad.publishZero()
        assertTrue(VirtualXboxPad.connected())
        val b = VirtualXboxPad.sequence()
        VirtualXboxPad.clear()
        assertFalse(VirtualXboxPad.connected())
        assertEquals(0, VirtualXboxPad.buttons())
        assertTrue(VirtualXboxPad.sequence() > b && b > a)
    }
}
