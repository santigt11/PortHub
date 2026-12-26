package dev.porthub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchSteamActivityTest {
    @Test fun hadesSteamShortcutCanOpenTheInstalledNativePort() {
        assertEquals("com.hades.port", LaunchSteamActivity.nativePackage(1145360))
        assertNull(LaunchSteamActivity.nativePackage(1030300))
        assertNull(LaunchSteamActivity.nativePackage(0))
    }
}
