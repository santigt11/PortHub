package dev.porthub

import android.app.Instrumentation
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.porthub.saves.SavePlan
import dev.porthub.device.InstalledDriver
import dev.porthub.ui.DriverSettingContent
import dev.porthub.ui.FailedStart
import dev.porthub.ui.LibraryContent
import dev.porthub.ui.TouchEditor
import dev.porthub.ui.driverChoices
import dev.porthub.ui.BackupsContent
import dev.porthub.ui.ConflictContent
import dev.porthub.ui.GateLine
import dev.porthub.ui.PanelBody
import dev.porthub.ui.PortHubTheme
import dev.porthub.ui.AdvancedTab
import dev.porthub.ui.ModsTab
import dev.porthub.ui.OptionsTab
import dev.porthub.ui.SavesTab
import dev.porthub.ui.SettingsFrame
import dev.porthub.ui.SettingsTab
import dev.porthub.ports.ChoiceSpec
import dev.porthub.ports.OptionSpec
import dev.porthub.ports.OptionTab
import androidx.compose.ui.focus.FocusRequester
import dev.porthub.ui.SyncContent
import dev.porthub.ui.SyncLabel
import java.io.File

/**
 * Shows the saves panels with made-up data, to compare them with the plan's pictures:
 * `am instrument -w -e panel sync|open|unknown|conflict|conflictoff|backups|settings-graphics|settings-controls|settings-mods|settings-saves|settings-advanced|drivers|driverswork|failed dev.porthub.test/dev.porthub.BridgeCheck`
 */
object PanelShots {
    fun show(i: Instrumentation, panel: String) {
        val activity = i.startActivitySync(Intent(i.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
        i.runOnMainSync {
            activity.setContent { PortHubTheme { Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), Alignment.Center) { Show(panel) } } }
        }
        // The whole app, to drive by hand or with `input`.
        Thread.sleep(if (panel == "v4-app" || panel.startsWith("v4-owned")) 100_000 else 15_000)
    }

    @Composable private fun Show(panel: String) {
        val now = System.currentTimeMillis(); val day = 86_400_000L
        val plan = SavePlan(null, true, emptyList(), emptyList(), 0, emptyList(), now - 3_600_000, now - day, 3, 128_000, 3, 124_000, false)
        val synced = dev.porthub.saves.SaveStatus(dev.porthub.saves.SaveStatus.Kind.SYNCED, now - day)
        if (panel.startsWith("v4-")) return V4Shot(panel.removePrefix("v4-"))
        if (panel.startsWith("settings")) return Settings(SettingsTab.valueOf(panel.substringAfter('-').uppercase()))
        Column(horizontalAlignment = Alignment.End) {
            SyncLabel("Steam Cloud", false, synced) {}
            PanelBody {
                when (panel) {
                    "drivers" -> LibraryContent(drivers, "a".repeat(64), { it.gpu != null }, true, listOf("Hades II"), null, null, {}, {}, {}, {})
                    "driverswork" -> LibraryContent(emptyList(), "system", { true }, true, listOf("Hades II"), "Testing the driver on this device", null, {}, {}, {}, {})
                    "failed" -> PortHubApp.services.let { s ->
                        FailedStart(s.recipes.all.first { it.id == "hades2-macos" }, dev.porthub.store.LibraryGame(dev.porthub.store.Store.STEAM, "1145350", "Hades II"), "a", true) {}
                    }
                    "conflict" -> ConflictContent(plan, true, "Steam") {}
                    "conflictoff" -> ConflictContent(plan, false, "GOG") {}
                    "backups" -> BackupsContent("SilksongAndroid", "Steam Cloud", listOf(File("2026-12-16 01-37-16 device")), true, {}, {})
                    "open" -> SyncContent("Steam", "SilksongAndroid", synced, true, true, null, { GateLine(Actions.SaveGate.OPEN, false) {} }, {}, {}, {}, {})
                    "unknown" -> SyncContent("Steam", "SilksongAndroid", synced, true, true, null, { GateLine(Actions.SaveGate.UNKNOWN, false) {} }, {}, {}, {}, {})
                    else -> SyncContent("Steam", "SilksongAndroid", synced, true, false, null, {}, {}, {}, {}, {})
                }
            }
        }
    }

    private val drivers = listOf(
        InstalledDriver("a".repeat(64), "Turnip v26.0.0 R1", "Mesa", "", "26.0.0", 27, "a.so", emptyMap(), 14_000_000, "Turnip Adreno (TM) 650", "1.4"),
        InstalledDriver("b".repeat(64), "Turnip A8xx", "Mesa", "", "25.3", 27, "b.so", emptyMap(), 12_000_000),
    )

    @Composable private fun Settings(tab: SettingsTab) {
        val choices = listOf(ChoiceSpec("a", "Automatic"), ChoiceSpec("b", "Off"))
        val options = listOf("Touch overlay", "Controller layout", "Vibration").map { OptionSpec(it, OptionTab.CONTROLS, it, "a", choices) }
        SettingsFrame("SilksongAndroid", listOf("SilksongAndroid"), {}, SettingsTab.entries, tab, {}, FocusRequester(), if (tab == SettingsTab.CONTROLS) ({}) else null) {
            when (tab) {
                SettingsTab.MODS -> ModsTab(
                    listOf("AutoMap" to true, "Healthbar & Damage Show" to false, "Completionist Map" to true).map { (n, on) ->
                        dev.porthub.ports.Mod(n, n, "1.2", "", on, listOf(dev.porthub.ports.ModOption(listOf("ShowHealth"), "true", dev.porthub.ports.ModOption.Kind.SWITCH)))
                    }, emptySet(), null, { _, _ -> }, { _, _, _ -> }, {},
                )
                SettingsTab.SAVES -> SavesTab(dev.porthub.store.Store.STEAM, true, false, null, {}, {}, {})
                SettingsTab.ADVANCED -> AdvancedTab(true, true, 61_000_000, emptyList(), {}, {}, {}, onSafe = {})
                SettingsTab.GRAPHICS -> {
                    DriverSettingContent(driverChoices(drivers, null), drivers[0].id, "The game crashed while starting with ${drivers[0].name}, so it uses Android's own driver now.", true, {}, {}, {})
                    val all = PortHubApp.services.recipes.all
                    OptionsTab(all.first { it.id == "darkwood-unity" }.settings!!.options, mapOf("resolution" to "720"), true, false, {}) { _, _ -> }
                }
                else -> TouchEditor(dev.porthub.touch.TouchSettings.standard()) { null }
            }
        }
    }
}
