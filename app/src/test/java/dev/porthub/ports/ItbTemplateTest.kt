package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** The Into the Breach template APK (tools/itb-runner/template) as ItbBuilder rewrites it. */
class ItbTemplateTest {
    private fun strings(file: ByteArray): List<String> {
        val seen = ArrayList<String>()
        ResStrings.rewrite(file) { seen.add(it); it }
        return seen
    }

    private fun template(): ZipFile? =
        File("../tools/itb-runner/template/build/outputs/apk/release")
            .listFiles { f -> f.name.endsWith(".apk") }
            ?.firstOrNull()?.let(::ZipFile)

    @Test fun theKeyboardHidesTheTouchPad() {
        val activity = File("../tools/itb-runner/template/java/dev/porthub/itbprobe/GameActivity.java").readText()
        assertTrue(activity.contains("touch.typing(on)"))
        val manifest = File("../tools/itb-runner/template/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("stateAlwaysHidden|adjustNothing"))
        val overlay = File("../tools/bridge/touch/dev/porthub/touch/TouchOverlay.java").readText()
        assertTrue(overlay.contains("FLAG_ALT_FOCUSABLE_IM"))
    }

    @Test fun runnerLibrariesGoUnderTheArm64LibDirectory() {
        assertEquals("lib/arm64-v8a/libporthub_itb.so", TemplateApk.libPath("libporthub_itb.so"))
        assertEquals("lib/arm64-v8a/libfmod.so", TemplateApk.libPath("lib/arm64-v8a/libfmod.so"))
    }

    @Test fun renamesPackageAndKeepsTheRunnerClasses() {
        val zip = template()
        assumeTrue("ITB template APK not built", zip != null)
        zip!!.use { z ->
            val manifest = z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes()
            val arsc = z.getInputStream(z.getEntry("resources.arsc")).readBytes()
            val names = strings(manifest)
            assertTrue(ItbBuilder.TEMPLATE_PACKAGE in names)
            assertTrue("${ItbBuilder.TEMPLATE_PACKAGE}.porthub" in names)
            assertTrue("dev.porthub.itbprobe.GameActivity" in names)
            assertTrue("dev.porthub.itbprobe.LaunchActivity" in names)
            assertTrue(ItbBuilder.TEMPLATE_TITLE in strings(arsc))

            val pkg = "dev.porthub.intothebreach"
            val m2 = ResStrings.setVersionCode(ResStrings.rewrite(manifest) { s ->
                when {
                    s == ItbBuilder.TEMPLATE_PACKAGE -> pkg
                    s.startsWith("${ItbBuilder.TEMPLATE_PACKAGE}.") -> pkg + s.removePrefix(ItbBuilder.TEMPLATE_PACKAGE)
                    else -> s
                }
            }, 29_000_000)
            val renamed = strings(m2)
            assertTrue(pkg in renamed)
            assertTrue("$pkg.porthub" in renamed)
            assertFalse(ItbBuilder.TEMPLATE_PACKAGE in renamed)
            assertTrue("dev.porthub.itbprobe.GameActivity" in renamed)
            assertEquals(m2.size, ByteBuffer.wrap(m2).order(ByteOrder.LITTLE_ENDIAN).getInt(4))

            val a2 = ResStrings.renameTablePackage(
                ResStrings.rewrite(arsc) { s -> if (s == ItbBuilder.TEMPLATE_TITLE) "Into the Breach" else s },
                pkg,
            )
            assertTrue("Into the Breach" in strings(a2))
            assertEquals(a2.size, ByteBuffer.wrap(a2).order(ByteOrder.LITTLE_ENDIAN).getInt(4))
            assertTrue(z.getEntry("classes.dex") != null)
            assertTrue(z.entries().asSequence().any { it.name.startsWith("res/") && it.name.endsWith(".png") })
        }
    }
}
