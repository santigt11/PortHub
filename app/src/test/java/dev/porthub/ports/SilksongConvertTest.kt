package dev.porthub.ports

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The phone conversion settings must stay within the cooling / time budget tested on Exynos. */
class SilksongConvertTest {
    @Test fun silksongUsesFastestAstcAndKeepsTheMemoryFriendlyShape() {
        val config = Json.parseToJsonElement(File("src/main/assets/unity/silksong/convert.json").readText()).jsonObject
        val textures = config.getValue("textures").jsonObject
        assertEquals("fastest", textures.getValue("quality").jsonPrimitive.content)
        assertEquals("guided", textures.getValue("mode").jsonPrimitive.content)
        assertEquals("keep", textures.getValue("readable").jsonPrimitive.content)
        assertEquals(1.0, textures.getValue("scale").jsonPrimitive.double, 0.0)
        assertEquals(listOf(4, 4), textures.getValue("block").jsonArray.map { it.jsonPrimitive.int })
    }
}
