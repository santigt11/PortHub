package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ForkBuildTest {
    @Test fun `reads our build number from tags and version names`() {
        assertEquals(4, forkBuild("porthub-4"))
        assertEquals(3, forkBuild("porthub.3"))
        assertEquals(2, forkBuild("0.1.8-porthub2"))
        assertEquals(12, forkBuild("v0.1.15-porthub.12"))
        // An app that doesn't say which build it is.
        assertNull(forkBuild("2.2.1"))
        assertNull(forkBuild(""))
        assertNull(forkBuild(null))
    }
}
