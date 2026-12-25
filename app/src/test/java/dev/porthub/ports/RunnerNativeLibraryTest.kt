package dev.porthub.ports

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NativeActivity loads [meta-data android.app.lib_name] through its own code path, which does not make the library's
 * JNI exports visible to Java. Each runner that exposes native methods from its GameActivity must load the library
 * from Java before super.onCreate(state), so the first native call (touch overlay startup) resolves.
 */
class RunnerNativeLibraryTest {
    @Test fun nativeLibraryIsRegisteredBeforeSuperOnCreate() {
        val runners = mapOf(
            "Keep Driving" to ("../tools/keepdriving-runner/template/java/dev/porthub/kdprobe/GameActivity.java" to "kdprobe"),
            "Into the Breach" to ("../tools/itb-runner/template/java/dev/porthub/itbprobe/GameActivity.java" to "porthub_itb"),
            "Hades" to ("../tools/hades-runner/GameActivity.java" to "hadesprobe"),
            "macOS runner" to ("../tools/macos-runner/template/java/dev/porthub/macosrunner/GameActivity.java" to "porthub_macos"),
        )
        for ((runner, spec) in runners) {
            val (path, library) = spec
            val source = File(path).readText()
            val loadLibrary = source.indexOf("System.loadLibrary(\"$library\")")
            val superCreate = source.indexOf("super.onCreate(state)")
            assertTrue("$runner: missing System.loadLibrary(\"$library\") in $path", loadLibrary >= 0)
            assertTrue("$runner: missing super.onCreate(state) in $path", superCreate >= 0)
            assertTrue(
                "$runner: System.loadLibrary(\"$library\") must precede super.onCreate(state)",
                loadLibrary < superCreate,
            )
        }
    }
}
