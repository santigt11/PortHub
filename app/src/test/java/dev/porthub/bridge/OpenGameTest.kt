package dev.porthub.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenGameTest {
    @Test fun `a process Android started ahead of time isn't an open game`() = assertFalse(BridgeProvider.open(400, 0))

    @Test fun `a game in the background is open`() = assertTrue(BridgeProvider.open(400, 1))

    @Test fun `a game on screen is open`() = assertTrue(BridgeProvider.open(100, 1))

    @Test fun `a process that still does something is open`() = assertTrue(BridgeProvider.open(300, 0))

    @Test fun `it counts as open when Android doesn't say`() = assertTrue(BridgeProvider.open(400, -1))
}
