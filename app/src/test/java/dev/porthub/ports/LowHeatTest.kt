package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CPU selection shared by the heavy setup processes on any Android device. */
class LowHeatTest {
    @Test fun exynosMiddlePerformanceClusterIsChosen() {
        val online = (0..9).toList()
        val capacity = (0..3).associateWith { 261 } + (4..6).associateWith { 673 } +
            (7..8).associateWith { 753 } + mapOf(9 to 1024)
        assertEquals((4..7).toList(), LowHeat.selectCpus(online, capacity, emptyMap()))
    }

    @Test fun twoClustersUseTheUpperOneWhenItHasAtLeastTwoCpus() {
        val online = (0..7).toList()
        val capacity = (0..3).associateWith { 400 } + (4..7).associateWith { 1024 }
        assertEquals((4..7).toList(), LowHeat.selectCpus(online, capacity, emptyMap()))
    }

    @Test fun aSinglePrimeCoreClusterFallsBackToTheOtherCluster() {
        val online = (0..7).toList()
        val capacity = mapOf(0 to 1024) + (1..7).associateWith { 400 }
        assertEquals((1..4).toList(), LowHeat.selectCpus(online, capacity, emptyMap()))
    }

    @Test fun maxFrequencyIsUsedWhenCapacityIsMissing() {
        val online = (0..7).toList()
        val capacity = emptyMap<Int, Int>()
        val freq = (0..3).associateWith { 1_800_000L } + (4..7).associateWith { 2_800_000L }
        assertEquals((4..7).toList(), LowHeat.selectCpus(online, capacity, freq))
    }

    @Test fun uniformOrUnknownTopologyCapsToFourCpus() {
        assertEquals((0..3).toList(), LowHeat.selectCpus((0..7).toList(), emptyMap(), emptyMap()))
        assertEquals(emptyList<Int>(), LowHeat.selectCpus(emptyList(), emptyMap(), emptyMap()))
    }

    @Test fun threadsNeverExceedTheCoolingCap() {
        assertTrue(LowHeat.threads() in 1..4)
    }

    @Test fun maskIsHexAndRejectsUnrepresentableCpu() {
        assertEquals("f0", LowHeat.mask(listOf(4, 5, 6, 7)))
        assertNull(LowHeat.mask(emptyList()))
        assertNull(LowHeat.mask(listOf(64)))
    }
}
