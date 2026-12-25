package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class IisuExportTest {
    @Test fun steamShortcutsDeduplicateIdsAndSanitizeNames() {
        val list = IisuExport.steamShortcuts(listOf("Hollow Knight: Silksong" to 1030300, "Other copy" to 1030300, "Hades" to 1145360))
        assertEquals(2, list.size)
        assertEquals("Hollow Knight Silksong.steam", list[0].fileName)
        assertEquals("1030300", list[0].contents)
        assertEquals("Hades.steam", list[1].fileName)
    }

    @Test fun addsPortHubToSteamAndWindowsButLeavesOtherConsolesAlone() {
        val source = """
        {"consoles":[
          {"shortName":"gba","emulators":[{"id":"X","name":"X","routeType":"uri","commands":[],"packages":["x"]}]},
          {"shortName":"steam","emulators":[{"id":"GAMENATIVE","name":"GameNative","routeType":"fileContent","commands":[],"packages":["app.gamenative"]}]},
          {"shortName":"windows","emulators":[]}
        ]}
        """.trimIndent()
        val out = IisuConfig.addEmulator(source)
        val root = kotlinx.serialization.json.Json.parseToJsonElement(out).jsonObject
        val consoles = root["consoles"]!!.jsonArray
        assertEquals(3, consoles.size)
        val gba = consoles[0].jsonObject["emulators"]!!.jsonArray
        assertEquals(1, gba.size)
        val steam = consoles[1].jsonObject["emulators"]!!.jsonArray
        assertEquals(2, steam.size)
        assertEquals("PORTHUB", steam[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(IisuConfig.COMMAND, steam[0].jsonObject["commands"]!!.jsonArray[0].jsonObject["command"]!!.jsonPrimitive.content)
        val win = consoles[2].jsonObject["emulators"]!!.jsonArray
        assertEquals("PORTHUB", win[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(out, IisuConfig.addEmulator(out))
    }

    @Test fun addsSupportedEmulatorAlphabetically() {
        val source = """[{"name":"AetherSX2","packages":["xyz.aethersx2.android"]},{"name":"RetroArch","packages":["com.retroarch"]}]"""
        val out = IisuConfig.addSupported(source)
        val arr = kotlinx.serialization.json.Json.parseToJsonElement(out).jsonArray
        assertEquals(listOf("AetherSX2", "PortHub", "RetroArch"), arr.map { it.jsonObject["name"]!!.jsonPrimitive.content })
        assertEquals("dev.porthub", arr[1].jsonObject["packages"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals(out, IisuConfig.addSupported(out))
        assertFalse(out.contains("AetherSX2 Turnip"))
        assertTrue(out.contains("PortHub"))
    }
}
