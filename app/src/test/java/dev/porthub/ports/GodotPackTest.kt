package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GodotPackTest {
    private fun pack(flags: Int = 0) = ByteBuffer.allocate(100).order(ByteOrder.LITTLE_ENDIAN)
        .put("GDPC".toByteArray()).putInt(2).putInt(4).putInt(1).putInt(1).putInt(flags).array()

    private fun read(bytes: ByteArray) = File.createTempFile("pack", null).let { f -> f.writeBytes(bytes); GodotPack.read(f).also { f.delete() } }

    @Test fun `a pack is found alone and at the end of a program`() {
        assertEquals(GodotPack("4.1.1", false), read(pack()))
        val end = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(100).put("GDPC".toByteArray()).array()
        assertEquals(GodotPack("4.1.1", false), read(ByteArray(5000) + pack() + end))
        assertEquals(true, read(pack(flags = 1))?.encrypted)
    }

    @Test fun `anything else has none`() {
        assertNull(read(ByteArray(0)))
        assertNull(read(ByteArray(5000)))
        val lies = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(1L shl 40).put("GDPC".toByteArray()).array()
        assertNull(read(ByteArray(5000) + lies))
    }

    @Test fun `files are read from both kinds of pack`() {
        fun entry(name: String, from: Long, size: Long, flags: Int = 0) = ByteBuffer.allocate(4 + 24 + 36).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(24).put(name.toByteArray().copyOf(24)).putLong(from).putLong(size).put(ByteArray(16)).putInt(flags).array()
        val list = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(3).array() +
            entry("res://project.binary", 0, 5) + entry(".godot/uid_cache.bin", 5, 3) + entry("secret", 0, 2, flags = 1)
        val data = "HELLOuid".toByteArray()
        fun header(format: Int, base: Long, table: Long) = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN)
            .put("GDPC".toByteArray()).putInt(format).putInt(4).putInt(6).putInt(0).putInt(2).putLong(base).putLong(table).array()
        for (bytes in listOf(header(3, 96, 96L + data.size) + data + list, header(2, 96L + list.size, 0) + list + data)) {
            val f = File.createTempFile("pack", null).apply { writeBytes(bytes) }
            val found = GodotPack.files(f, setOf("project.binary", ".godot/uid_cache.bin", "secret", "missing")).also { f.delete() }
            assertEquals(mapOf("project.binary" to "HELLO", ".godot/uid_cache.bin" to "uid"), found.mapValues { String(it.value) })
        }
    }

    @Test fun `the Sentry stand-in's classes join the game's list, but not twice`() {
        val own = "list=[{\n\"class\": &\"SentryUser\",\n\"path\": \"res://user.gd\"\n}]\n"
        val list = GodotBuilder.withSentry(own.toByteArray()).decodeToString()
        assertTrue(list.startsWith(own.substringBefore("]")) && list.endsWith("\"res://porthub/sentry/SentryFeedback.gd\"\n}]\n"))
        assertEquals(1, Regex("&\"SentryUser\"").findAll(list).count())
        assertEquals("list=[]", GodotBuilder.withSentry("list=[]".toByteArray()).decodeToString())
        for (name in Regex("res://porthub/(\\S+)\"").findAll(list)) assertTrue(File("../tools/godot-runner/template/assets/porthub/${name.groupValues[1]}").exists())
    }

    @Test fun `PortHub has a template for every Godot game's version`() {
        val lists = listOf("build.gradle.kts", "../tools/godot-runner/template/build.gradle.kts").map { File(it).readText() }
        val godot = RecipeRepository.parse(File("src/main/assets/recipes.json").readText()).mapNotNull { it.godot }
        assertTrue(godot.isNotEmpty())
        for (g in godot) assertTrue(g.version, lists.all { "\"${g.version}\"" in it } && (if (g.dotnet == null) "/${g.version}.stable/" else "/${g.version}-stable/godot-lib.${g.version}.stable.mono.") in g.engine.url)
    }

    /** A pack the way Godot 4.2 writes one, with one file. */
    private fun pack42(name: String, content: ByteArray): ByteArray {
        val path = "res://$name".toByteArray()
        return java.nio.ByteBuffer.allocate(96 + 4 + 4 + path.size + 36 + content.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(0x43504447).putInt(2).putInt(4).putInt(2).putInt(2).putInt(0).putLong((96 + 8 + path.size + 36).toLong()).position(96).let { it as java.nio.ByteBuffer }
            .putInt(1).putInt(path.size).put(path).putLong(0).putLong(content.size.toLong()).put(ByteArray(16)).putInt(0).put(content).array()
    }

    @Test fun `a file added to a pack is found the way Godot looks for it, and can be replaced`() {
        val f = java.io.File.createTempFile("game", ".pck")
        try {
            val before = pack42("project.binary", "settings".toByteArray())
            f.writeBytes(before)
            for (note in listOf("first", "the second, a longer one")) {
                GodotPack.add(f, "a/note", note.toByteArray())
                assertEquals("4.2.2", GodotPack.read(f)!!.version)
                val b = java.nio.ByteBuffer.wrap(f.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                // As in PackedSourcePCK::try_open_pack.
                val end = b.capacity()
                assertEquals(0x43504447, b.getInt(end - 4))
                val start = end - 12 - b.getLong(end - 12).toInt()
                assertEquals(0x43504447, b.getInt(start))
                val base = b.getLong(start + 24).toInt()
                b.position(start + 96)
                val files = List(b.int) {
                    val path = ByteArray(b.int).also { p -> b.get(p) }.decodeToString().trimEnd('\u0000')
                    val at = base + b.long.toInt()
                    val size = b.long.toInt()
                    b.position(b.position() + 20)
                    path to String(b.array(), at, size)
                }
                assertEquals(listOf("res://project.binary" to "settings", "res://a/note" to note), files)
                assertEquals(end - 12, b.position())
            }
            assertEquals(before.drop(4), f.readBytes().take(before.size).drop(4))
        } finally {
            f.delete()
        }
    }
}
