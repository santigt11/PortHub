package dev.porthub.device

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a device profile must be probed again before choosing files (Hades needs BC7 known). */
class DeviceProfilesTest {
    private fun profile(probed: Boolean = true, firmware: String = "fw", bc7: Boolean? = true) =
        DeviceProfile(
            manufacturer = "PortHub", model = "Test", sdk = 37, abis = listOf("arm64-v8a"),
            firmware = firmware, bc7 = bc7, probed = probed,
        )

    @Test fun anUnprobedProfileNeedsTheProbe() {
        assertTrue(DeviceProfiles.needsProbe(profile(probed = false), "fw"))
        assertTrue(DeviceProfiles.needsProbe(profile(probed = false, bc7 = true), "fw", requireBc7 = true))
    }

    @Test fun aKnownProfileOnTheSameFirmwareIsReady() {
        assertFalse(DeviceProfiles.needsProbe(profile(), "fw"))
        assertFalse(DeviceProfiles.needsProbe(profile(bc7 = false), "fw", requireBc7 = true))
        assertFalse(DeviceProfiles.needsProbe(profile(bc7 = true), "fw", requireBc7 = true))
    }

    @Test fun firmwareChangesInvalidateTheSavedProfile() {
        assertTrue(DeviceProfiles.needsProbe(profile(firmware = "old"), "new"))
        assertTrue(DeviceProfiles.needsProbe(profile(firmware = "old", bc7 = false), "new", requireBc7 = true))
    }

    @Test fun hadesRequiresBc7ButOtherRecipesCanUseTheProfileAsIs() {
        val unknown = profile(bc7 = null)
        assertFalse("other recipes don't need BC7", DeviceProfiles.needsProbe(unknown, "fw"))
        assertTrue("Hades must not guess BC7", DeviceProfiles.needsProbe(unknown, "fw", requireBc7 = true))
    }
}
