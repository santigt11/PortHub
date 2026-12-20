package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Persistent signed-app cache used to skip rebuilding/reinstalling unchanged ports. */
class BuiltAppStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun commitMovesApkAndRemembersInputs() {
        val store = BuiltAppStore(File(tmp.root, "built"), now = { 1234L })
        val built = File(tmp.root, "work/signed.apk").apply { parentFile?.mkdirs(); writeText("apk-bytes") }
        val cached = store.commit("keep-driving", "dev.porthub.keepdriving", "inputs-v1", "signer-a", built, "sha1")
        assertNotNull(cached)
        assertEquals(1234L, cached!!.builtAt)
        assertFalse("source APK is moved out of the work dir", built.exists())
        assertTrue(store.apk("keep-driving").isFile)
        assertEquals("apk-bytes", store.apk("keep-driving").readText())
        assertEquals("inputs-v1", store.find("keep-driving", "dev.porthub.keepdriving", "inputs-v1", "signer-a")?.inputs)
        assertNull(store.find("keep-driving", "dev.porthub.keepdriving", "inputs-v2", "signer-a"))
        assertNull(store.find("keep-driving", "dev.porthub.keepdriving", "inputs-v1", "signer-b"))
        assertNull(store.find("keep-driving", "dev.porthub.other", "inputs-v1", "signer-a"))
    }

    @Test fun deletingTheApkOrForgettingInvalidatesTheCache() {
        val store = BuiltAppStore(File(tmp.root, "built"))
        val built = File(tmp.root, "signed.apk").apply { writeText("apk") }
        store.commit("itb", "dev.porthub.intothebreach", "in", "signer", built, "sha")
        store.apk("itb").delete()
        assertNull(store.find("itb", "dev.porthub.intothebreach", "in", "signer"))

        val again = File(tmp.root, "signed2.apk").apply { writeText("apk2") }
        store.commit("itb", "dev.porthub.intothebreach", "in", "signer", again, "sha")
        assertTrue(store.list("itb").isNotEmpty())
        store.forget("itb")
        assertNull(store.record("itb"))
        assertTrue(store.list("itb").isEmpty())
    }

    @Test fun committingAnApkAlreadyInTheCacheKeepsIt() {
        val store = BuiltAppStore(File(tmp.root, "built"))
        val first = File(tmp.root, "signed.apk").apply { writeText("apk") }
        store.commit("silksong-unity", "dev.porthub.silksong", "in", "signer", first, "sha")
        val cached = store.apk("silksong-unity")
        val second = store.commit("silksong-unity", "dev.porthub.silksong", "in2", "signer", cached, "sha2")
        assertNotNull(second)
        assertTrue(cached.isFile)
        assertEquals("in2", store.find("silksong-unity", "dev.porthub.silksong", "in2", "signer")?.inputs)
    }
}
