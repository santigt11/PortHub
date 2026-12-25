package dev.porthub.bridge

import android.content.ContextWrapper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StartsTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeContext(private val dir: File) : ContextWrapper(null) {
        override fun getFilesDir(): File = dir
    }

    @Test fun `staying on screen clears the starting marker`() {
        val dir = tmp.newFolder()
        File(dir, "porthub_starting").writeText("driver-id")
        Starts.ran(FakeContext(dir))
        assertTrue(File(dir, "porthub_ran").exists())
        assertFalse("a forced stop after the game got going must not look like a crash", File(dir, "porthub_starting").exists())
    }
}
