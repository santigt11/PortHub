package dev.porthub

import android.app.Activity
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import dev.porthub.ports.PortBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Asks an installed game app for its status as PortHub, which adb's shell can't do (it has no package name there):
 * `am instrument -w -e pkg <package> dev.porthub.test/dev.porthub.BridgeCheck`. Prints the answer, or why there is none.
 * `-e drivers a.zip,b.zip` adds each package to the driver library, gives the app the last one that was accepted and then takes them
 * out of the library again (the app keeps its copy; `-e drivers none` has it go back to Android's driver). `-e safe 1` asks for a safe start.
 * `-e touch read|show|standard` prints the app's touch settings, after keeping them visible beside a controller or going back to the
 * standard ones; `-e touch check` tests how touch layouts are read. `-e access a,b` prints which of those apps have access to all files.
 * `-e clean <text in base64>` prints the text as a report would show it.
 */
class BridgeCheck : Instrumentation() {
    private lateinit var pkg: String
    private var panel: String? = null
    private var drivers: List<String> = emptyList()
    private var safe = false
    private var touch: String? = null
    private var access: String? = null
    private var clean: String? = null
    private var update: String? = null
    override fun onCreate(arguments: Bundle) { super.onCreate(arguments); pkg = arguments.getString("pkg").orEmpty(); panel = arguments.getString("panel")
        drivers = arguments.getString("drivers").orEmpty().split(',').filter { it.isNotEmpty() }; safe = arguments.getString("safe") != null; touch = arguments.getString("touch"); access = arguments.getString("access"); clean = arguments.getString("clean"); update = arguments.getString("update"); start()
    }

    @Suppress("DEPRECATION")
    override fun onStart() {
        val out = Bundle()
        if (touch == "check") pkg = targetContext.packageName
        panel?.let { PanelShots.show(this, it); return finish(Activity.RESULT_OK, out) }
        clean?.let {
            // Android matches patterns with its own engine, which the unit tests don't use.
            val began = System.nanoTime()
            val text = dev.porthub.diagnostics.ReportCleaner.clean(android.util.Base64.decode(it, 0).decodeToString().replace("{long}", "a.".repeat(128 * 1024)))
            out.putString("clean", text.take(4_000)); out.putString("ms", ((System.nanoTime() - began) / 1_000_000).toString())
            return finish(Activity.RESULT_OK, out)
        }
        update?.let { files ->
            // What the updater says about each APK, by path.
            waitForIdleSync()
            files.split(',').forEach { out.putString(it, dev.porthub.PortHubApp.services.updater.problemWith(java.io.File(it)) ?: "accepted") }
            return finish(Activity.RESULT_OK, out)
        }
        val ctx = targetContext
        access?.let { pkgs ->
            pkgs.split(',').forEach { out.putString(it, dev.porthub.ports.FileAccess.granted(ctx, it).toString()) }
            return finish(Activity.RESULT_OK, out)
        }
        val cert = ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners[0].toByteArray()
        val bridge = PortBridge(ctx, CoroutineScope(Dispatchers.IO))
        waitForIdleSync() // the app has its services
        if (drivers.isNotEmpty() || safe) {
            runBlocking {
                val registry = PortHubApp.services.drivers
                val before = registry.installed.value.map { it.id }
                out.putString("supported", registry.supported().toString())
                val added = drivers.filter { it != "none" }.mapNotNull { zip ->
                    runCatching { registry.add(Uri.fromFile(java.io.File(zip))) }.onSuccess { out.putString("added-$zip", "$it usable ${registry.usable(it)}") }
                        .onFailure { out.putString("refused-$zip", it.toString()) }.getOrNull()
                }
                if (drivers.isNotEmpty()) added.lastOrNull().let { d -> out.putString("sent", bridge.setDriver(pkg, cert, d, d?.let(registry::folder)).toString()) }
                added.filter { it.id !in before }.forEach { registry.remove(it) }
                out.putString("left", registry.installed.value.toString())
                if (safe) out.putString("safe", bridge.startSafe(pkg, cert).toString())
                out.putString("status", bridge.status(pkg, cert).toString())
            }
            return finish(Activity.RESULT_OK, out)
        }
        touch?.let { t ->
            if (t == "check") { out.putString("touch", runCatching { checkTouchLayouts(); "all right" }.getOrElse { it.toString() }); return finish(Activity.RESULT_OK, out) }
            val set = when (t) { "show" -> dev.porthub.touch.TouchSettings.standard().apply { hideWithPad = false }; "standard" -> dev.porthub.touch.TouchSettings.standard(); else -> null }
            out.putString("touch", runBlocking { bridge.touch(pkg, cert, set) }?.toJson().toString())
            return finish(Activity.RESULT_OK, out)
        }
        out.putString("host", bridge.hostProperties().replace('\n', ' '))
        out.putString("status", runBlocking { bridge.status(pkg, cert) }.toString())
        out.putString("wrongCert", runBlocking { bridge.status(pkg, ByteArray(8)) }.toString())
        for (v in listOf(mapOf("height" to 720, "fps" to 30), mapOf("fps" to 60), mapOf("fps" to 9999), mapOf("path" to 1), emptyMap()))
            out.putString("configure-$v", runBlocking { bridge.configure(pkg, cert, v) }.toString())
        for (m in listOf("status", "nonsense")) out.putString("raw-$m", runCatching {
            ctx.contentResolver.call(Uri.parse("content://$pkg.porthub"), m, null, null).apply { this?.size() }.toString()
        }.getOrElse { it.toString() })
        finish(Activity.RESULT_OK, out)
    }

    /** Here and not in the unit tests, because org.json is Android's. */
    private fun checkTouchLayouts() {
        val all = dev.porthub.touch.TouchSettings.standard().apply { dev.porthub.touch.TouchProfile.presets().drop(1).forEach { add(it) }; hideWithPad = false; active = 2 }
        all.profiles[0].controls[0].apply { label = "Go \"now\""; color = 0x3E8E5A; size = 1.25f }
        val json = all.toJson()
        check(dev.porthub.touch.TouchSettings.fromJson(json).toJson() == json) { "round trip" }
        val one = dev.porthub.touch.TouchSettings.export(all.profiles[0])
        check(dev.porthub.touch.TouchSettings.export(dev.porthub.touch.TouchSettings.importProfile(one)) == one) { "export round trip" }
        fun refused(what: String, text: String) {
            check(text != one) { "$what: the test changed nothing" }
            check(runCatching { dev.porthub.touch.TouchSettings.importProfile(text) }.exceptionOrNull() is IllegalArgumentException) { "$what was taken" }
        }
        refused("not JSON", "hello")
        refused("no layout", "{}")
        refused("too big", one + " ".repeat(70_000))
        refused("another version", one.replace("\"porthubTouchLayout\": 1", "\"porthubTouchLayout\": 2"))
        refused("an unknown button", one.replace("\"bind\": \"A\"", "\"bind\": \"RUN\""))
        refused("an unknown kind", one.replace("\"kind\": \"dpad\"", "\"kind\": \"script\""))
        refused("a huge control", one.replace("\"size\": 1.25", "\"size\": 99"))
        refused("a bad colour", one.replace("#3E8E5A", "javascript:"))
        refused("portrait", one.replace("\"landscape\"", "\"portrait\""))
        refused("a control off the screen", one.replace("\"x\": 0.5,", "\"x\": 1.5,"))
        val o = org.json.JSONObject(one); val c = o.getJSONObject("profile").getJSONArray("controls")
        for (i in 0 until 40) c.put(c.getJSONObject(1))
        refused("too many controls", o.toString())
    }
}
