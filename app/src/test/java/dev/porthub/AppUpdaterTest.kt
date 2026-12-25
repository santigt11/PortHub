package dev.porthub

import dev.porthub.ports.ApkIdentity
import dev.porthub.ports.ApkInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test fun comparesVersions() {
        assertTrue(AppUpdater.isNewer("0.2.0", "0.1.1"))
        assertTrue(AppUpdater.isNewer("0.1.10", "0.1.9"))
        assertTrue(AppUpdater.isNewer("1.0", "0.9.9"))
        assertFalse(AppUpdater.isNewer("0.1.1", "0.1.1"))
        assertFalse(AppUpdater.isNewer("0.1.0", "0.1.1"))
        assertFalse(AppUpdater.isNewer("0.1.1-beta", "0.1.1"))
    }

    @Test fun aPreviewMovesToTheFinishedVersion() {
        assertTrue(AppUpdater.isNewer("0.5.0", "0.5.0-preview.3"))
        assertTrue(AppUpdater.isNewer("0.5.1", "0.5.0-preview.3"))
        assertFalse("a fix for the older Stable would take the preview back", AppUpdater.isNewer("0.4.3", "0.5.0-preview.3"))
        assertFalse(AppUpdater.isNewer("0.5.0-preview.3", "0.5.0"))
        assertTrue(AppUpdater.isNewer("0.5.0-preview.10", "0.5.0-preview.9"))
        assertFalse(AppUpdater.isNewer("0.5.0-preview.1", "0.5.0-preview.1"))
        assertTrue(AppUpdater.isPreview("0.5.0-preview.1")); assertFalse(AppUpdater.isPreview("0.5.0"))
        val all = listOf(release("0.5.0"), release("0.4.3"), release("0.4.2"))
        fun versions(seen: String?, now: String) = AppUpdater.newIn(all, seen, now).map { it.version }
        assertEquals(listOf("0.5.0"), versions("0.5.0-preview.2", "0.5.0"))
        assertEquals(listOf("0.4.3"), versions("0.4.2", "0.5.0-preview.1"))
        assertEquals("its own notes aren't on GitHub", emptyList<String>(), versions(null, "0.5.0-preview.1"))
    }

    private val own = ApkIdentity("dev.porthub", 46, setOf("aa"))

    @Test fun acceptsOnlyANewerPortHubWithTheSameKey() {
        assertNull(AppUpdater.problem(own.copy(versionCode = 47), own))
        assertTrue("isn't an app" in AppUpdater.problem(null, own)!!)
        assertTrue("another app" in AppUpdater.problem(own.copy(packageName = "x.y"), own)!!)
        assertTrue("another key" in AppUpdater.problem(own.copy(versionCode = 47, signers = setOf("bb")), own)!!)
        assertTrue("older" in AppUpdater.problem(own.copy(versionCode = 45), own)!!)
    }

    @Test fun leavesUnreadableCertificatesToAndroid() {
        assertNull(AppUpdater.problem(own.copy(versionCode = 47, signers = emptySet()), own))
    }

    @Test fun waitsOnlyForAConfirmedInstall() {
        assertTrue(ApkInstaller.confirmed(0.9f))
        assertFalse(ApkInstaller.confirmed(0.8f)) // the dialog is still open, or was left
        assertFalse(ApkInstaller.confirmed(null)) // the session is gone
    }

    @Test fun tellsPlayProtectFromACancelledDialog() {
        assertTrue(ApkInstaller.blockedByCheck("INSTALL_FAILED_VERIFICATION_FAILURE: Install not allowed for file:///data/app/x.tmp"))
        assertFalse(ApkInstaller.blockedByCheck("INSTALL_FAILED_ABORTED: User rejected permissions"))
        assertFalse(ApkInstaller.blockedByCheck(null))
    }

    @Test fun readsGitHubsDigest() {
        assertEquals("ab12", AppUpdater.sha256Of("sha256:AB12"))
        assertNull(AppUpdater.sha256Of("md5:ab12"))
        assertNull(AppUpdater.sha256Of(null))
    }

    private fun release(v: String, body: String? = "notes $v", draft: Boolean = false, pre: Boolean = false) =
        AppUpdater.Release(tag_name = "v$v", body = body, draft = draft, prerelease = pre)

    @Test fun whatsNewCoversEveryVersionSinceTheLastOne() {
        val all = listOf(release("0.5.0"), release("0.4.10"), release("0.4.2"), release("0.4.3"), release("0.4.4", draft = true), release("0.4.5", pre = true), release("0.4.6", body = " "))
        fun versions(seen: String?, now: String) = AppUpdater.newIn(all, seen, now).map { it.version }
        assertEquals(listOf("0.4.10", "0.4.3"), versions("0.4.2", "0.4.10"))
        assertEquals("only this version when the last one isn't known", listOf("0.4.10"), versions(null, "0.4.10"))
        assertEquals("after going back a version", listOf("0.4.3"), versions("0.5.0", "0.4.3"))
        assertEquals("a version without a release", emptyList<String>(), versions(null, "0.6.0"))
    }

    @Test fun `an update found earlier is shown without asking again`() {
        val u = AppUpdater.Update("0.6.0", "notes", "https://example.org", dev.porthub.ports.ResolvedApk("https://example.org/a.apk", "a.apk", "v0.6.0", "ab"), 5)
        val json = dev.porthub.ports.PortJson.encodeToString(AppUpdater.Update.serializer(), u)
        assertEquals(u, AppUpdater.kept(json, "0.5.0"))
        assertEquals(null, AppUpdater.kept(json, "0.6.0"))
        assertEquals(null, AppUpdater.kept(null, "0.5.0"))
        assertEquals(null, AppUpdater.kept("0.6.0", "0.5.0"))
    }
}
