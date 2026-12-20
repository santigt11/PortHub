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

/** The Keep Driving template APK (tools/keepdriving-runner/template) as KeepDrivingBuilder rewrites it. */
class KeepDrivingTemplateTest {
    private fun strings(file: ByteArray): List<String> {
        val seen = ArrayList<String>()
        ResStrings.rewrite(file) { seen.add(it); it }
        return seen
    }

    /** Built by :keepdriving-template:assembleRelease; skipped when it hasn't been built. */
    private fun template(): ZipFile? =
        File("../tools/keepdriving-runner/template/build/outputs/apk/release")
            .listFiles { f -> f.name.endsWith(".apk") }
            ?.firstOrNull()?.let(::ZipFile)

    @Test fun renamesPackageAndKeepsTheRunnerClasses() {
        val zip = template()
        assumeTrue("Keep Driving template APK not built", zip != null)
        zip!!.use { z ->
            val manifest = z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes()
            val arsc = z.getInputStream(z.getEntry("resources.arsc")).readBytes()
            val names = strings(manifest)
            assertTrue(KeepDrivingBuilder.TEMPLATE_PACKAGE in names)
            assertTrue("${KeepDrivingBuilder.TEMPLATE_PACKAGE}.porthub" in names)
            assertTrue("dev.porthub.kdprobe.GameActivity" in names)
            assertTrue("dev.porthub.kdprobe.LaunchActivity" in names)
            assertTrue(KeepDrivingBuilder.TEMPLATE_TITLE in strings(arsc))

            // The same rewrite KeepDrivingBuilder applies to the manifest.
            val pkg = "dev.porthub.keepdriving"
            val m2 = ResStrings.setVersionCode(ResStrings.rewrite(manifest) { s ->
                when {
                    s == KeepDrivingBuilder.TEMPLATE_PACKAGE -> pkg
                    s.startsWith("${KeepDrivingBuilder.TEMPLATE_PACKAGE}.") -> pkg + s.removePrefix(KeepDrivingBuilder.TEMPLATE_PACKAGE)
                    else -> s
                }
            }, 29_000_000)
            val renamed = strings(m2)
            assertTrue(pkg in renamed)
            assertTrue("$pkg.porthub" in renamed)
            assertFalse(KeepDrivingBuilder.TEMPLATE_PACKAGE in renamed)
            assertTrue("dev.porthub.kdprobe.GameActivity" in renamed)
            assertEquals(m2.size, ByteBuffer.wrap(m2).order(ByteOrder.LITTLE_ENDIAN).getInt(4))

            val a2 = ResStrings.renameTablePackage(
                ResStrings.rewrite(arsc) { s -> if (s == KeepDrivingBuilder.TEMPLATE_TITLE) "Keep Driving" else s },
                pkg,
            )
            assertTrue("Keep Driving" in strings(a2))
            assertEquals(a2.size, ByteBuffer.wrap(a2).order(ByteOrder.LITTLE_ENDIAN).getInt(4))

            assertTrue(z.getEntry("classes.dex") != null)
            assertTrue(z.entries().asSequence().any { it.name.startsWith("res/") && it.name.endsWith(".png") })
        }
    }
}
