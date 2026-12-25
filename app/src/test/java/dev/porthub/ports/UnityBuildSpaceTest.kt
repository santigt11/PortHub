package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnityBuildSpaceTest {
    private val gb = 1L shl 30

    @Test fun `the app fits`() {
        assertNull(UnityBuilder.roomToBuild(gb, gb + (256L shl 20)))
    }

    @Test fun `no room is said before writing`() {
        assertEquals(
            "It needs 1.3 GB of internal storage, and 1.0 GB is free. Free up some space and continue. What's downloaded is kept.",
            UnityBuilder.roomToBuild(gb, gb),
        )
    }
}
