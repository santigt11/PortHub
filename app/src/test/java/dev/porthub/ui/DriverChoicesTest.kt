package dev.porthub.ui

import dev.porthub.device.DriverPolicy
import dev.porthub.device.InstalledDriver
import org.junit.Assert.assertEquals
import org.junit.Test

class DriverChoicesTest {
    private fun driver(id: String, name: String) =
        InstalledDriver(id = id, name = name, library = "vulkan.so", files = emptyMap(), bytes = 1)

    @Test fun listsTheGlobalDriverOnceAsTheDefault() {
        val radv = driver("radv-id", "RADV Xclipse")
        val turnip = driver("turnip-id", "Turnip")
        assertEquals(
            listOf(
                "Default (RADV Xclipse)" to null,
                "Android's own" to DriverPolicy.SYSTEM,
                "Turnip" to "turnip-id",
            ),
            driverChoices(listOf(radv, turnip), radv),
        )
    }

    @Test fun keepsEveryInstalledDriverWhenTheDefaultIsAndroid() {
        val radv = driver("radv-id", "RADV Xclipse")
        val turnip = driver("turnip-id", "Turnip")
        assertEquals(
            listOf(
                "System default" to null,
                "RADV Xclipse" to "radv-id",
                "Turnip" to "turnip-id",
            ),
            driverChoices(listOf(radv, turnip), null),
        )
    }
}
