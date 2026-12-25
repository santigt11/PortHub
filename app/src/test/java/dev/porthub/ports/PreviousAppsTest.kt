package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PreviousAppsTest {
    @get:Rule val tmp = TemporaryFolder()
    private var free = Long.MAX_VALUE / 4
    private val apps by lazy { PreviousApps(File(tmp.root, "previous")) { free } }
    private fun app(text: String) = File(tmp.root, "installed.apk").apply { writeText(text) }
    private fun take(text: String, code: Long = 1) = apps.take("game", app(text), "dev.porthub.game", code, 100) { it.readText() }

    @Test fun keepsTheReplacedAppOnlyOnceTheNewOneIsInstalled() {
        assertTrue(take("one"))
        assertNull(apps.get("game"))
        apps.commit("game", "build 1")
        assertEquals("one", apps.file("game").readText())
        assertEquals("one", apps.get("game")!!.sha256)
    }

    @Test fun aDeclinedInstallKeepsTheOlderOne() {
        take("one"); apps.commit("game", "build 1")
        take("two"); apps.discard("game")
        assertEquals("one", apps.file("game").readText())
        assertEquals("one", apps.get("game")!!.sha256)
    }

    @Test fun remembersWhichGameFilesEachAppIsFor() {
        apps.commit("game", "build 1")
        take("one"); apps.commit("game", "build 2")
        assertEquals("build 1", apps.get("game")!!.gameBuild)
        assertEquals("build 2", apps.installedBuild("game"))
        assertEquals(false, PreviousApps.fits(apps.get("game")!!, "build 2"))
        assertEquals(true, PreviousApps.fits(apps.get("game")!!, "build 1"))
        assertNull(PreviousApps.fits(apps.get("game")!!, null))
    }

    @Test fun goingBackSwapsTheTwo() {
        take("one", 1); apps.commit("game", "same")
        take("two", 2); assertTrue(apps.setAside("game")); apps.commit("game", "same")
        assertEquals("two", apps.file("game").readText())
        assertEquals(2, apps.get("game")!!.versionCode)
    }

    @Test fun withoutRoomNothingIsKept() {
        free = PreviousApps.RESERVE
        assertFalse(take("one"))
        assertFalse(apps.setAside("game"))
    }

    @Test fun oneCutOffIsNeverOffered() {
        take("one"); apps.discardAll()
        apps.commit("game", null)
        assertNull(apps.get("game"))
        take("two"); apps.commit("game", null)
        apps.file("game").writeText("longer than before")
        assertNull(apps.get("game"))
        apps.delete("game")
        assertFalse(apps.file("game").exists())
    }
}
