package dev.porthub.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class ZipArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private val noise = Random(1).nextBytes(300_000)
    private val text = "the same words ".repeat(50_000).toByteArray()

    private fun zip(vararg files: Pair<String, ByteArray>, stored: Boolean = false, comment: String = ""): File = tmp.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { out ->
            if (comment.isNotEmpty()) out.setComment(comment)
            for ((name, bytes) in files) {
                out.putNextEntry(ZipEntry(name).apply {
                    if (stored) { method = ZipEntry.STORED; size = bytes.size.toLong(); crc = CRC32().apply { update(bytes) }.value }
                })
                out.write(bytes); out.closeEntry()
            }
        }
    }

    private fun <T> open(f: File, use: (ZipArchive) -> T): T = RandomAccessFile(f, "r").use { use(ZipArchive(it.channel)) }
    private fun ZipArchive.bytes(path: String) = open(entries.first { it.path == path }).use { it.readBytes() }

    @Test fun `reads what's packed, stored or deflated`() {
        for (stored in listOf(false, true)) open(zip("Game/a.dat" to noise, "Game/b é.txt" to text, "Game/empty" to ByteArray(0), stored = stored, comment = "PK a note")) { z ->
            assertEquals(listOf("Game/a.dat" to 300_000L, "Game/b é.txt" to text.size.toLong(), "Game/empty" to 0L), z.entries.map { it.path to it.size })
            assertArrayEquals(noise, z.bytes("Game/a.dat"))
            assertArrayEquals(text, z.bytes("Game/b é.txt"))
            assertEquals(0, z.bytes("Game/empty").size)
        }
    }

    @Test fun `leaves out folders and what macOS adds`() {
        open(zip("Game/" to ByteArray(0), "Game/x" to text, "__MACOSX/Game/._x" to text)) { z -> assertEquals(listOf("Game/x"), z.entries.map { it.path }) }
    }

    @Test fun `refuses paths that lead out of the game's folder`() {
        for (bad in listOf("../x", "a/../../x", "C:/x", "a\\..\\..\\x")) {
            val e = assertThrows(bad, IOException::class.java) { open(zip(bad to text)) {} }
            assertTrue(e.message, "unsafe name" in e.message!!)
        }
    }

    @Test fun `notices damage`() {
        val good = zip("a.dat" to noise, stored = true)
        val bytes = good.readBytes()
        bytes[5000] = (bytes[5000] + 1).toByte()
        good.writeBytes(bytes)
        val e = assertThrows(IOException::class.java) { open(good) { it.bytes("a.dat") } }
        assertTrue(e.message, "damaged at a.dat" in e.message!!)
        val cut = zip("a.dat" to noise)
        cut.writeBytes(cut.readBytes().copyOf(200_000))
        assertThrows(IOException::class.java) { open(cut) {} }
        assertThrows(IOException::class.java) { open(tmp.newFile().apply { writeBytes(noise) }) {} }
        assertThrows(IOException::class.java) { open(tmp.newFile()) {} }
    }

    /** A file that unpacks to more than the zip says would get past the check for free space. */
    @Test fun `stops at the size the zip gives`() {
        val f = zip("a.txt" to text)
        val bytes = f.readBytes()
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val at = (0 until bytes.size - 46).first { b.getInt(it) == 0x02014B50 }
        b.putInt(at + 24, 1000)
        f.writeBytes(bytes)
        assertThrows(IOException::class.java) { open(f) { it.bytes("a.txt") } }
    }

    @Test fun `says so when there's a password`() {
        val f = zip("a.txt" to text)
        val bytes = f.readBytes()
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val at = (0 until bytes.size - 46).first { b.getInt(it) == 0x02014B50 }
        b.putShort(at + 8, (b.getShort(at + 8).toInt() or 1).toShort())
        f.writeBytes(bytes)
        val e = assertThrows(IOException::class.java) { open(f) { it.bytes("a.txt") } }
        assertTrue(e.message, "password" in e.message!!)
    }

    @Test fun `refuses the same file twice, also in other capitals`() {
        // Java's own writer refuses equal names, so the second one is renamed afterwards.
        fun twice(second: String, a: ByteArray, b: ByteArray) = zip("save.dat" to a, "savX.dat" to b).also { f ->
            f.writeBytes(String(f.readBytes(), Charsets.ISO_8859_1).replace("savX.dat", second).toByteArray(Charsets.ISO_8859_1))
        }
        for (second in listOf("save.dat", "SAVE.dat")) {
            val e = assertThrows(second, IOException::class.java) { open(twice(second, text, noise)) {} }
            assertTrue(e.message, "same file twice" in e.message!!)
        }
        // Equal ones in other capitals can't lose anything.
        open(twice("SAVE.dat", text, text)) { assertEquals(2, it.entries.size) }
    }

    @Test fun `refuses impossible numbers in the large form`() {
        val good = large()
        val b = ByteBuffer.wrap(good).order(ByteOrder.LITTLE_ENDIAN)
        val end = (0 until good.size - 56).first { b.getInt(it) == 0x06064B50 }
        // The number of files, the list's size and where it starts.
        for (field in listOf(32, 40, 48)) for (value in listOf(-1L, Long.MIN_VALUE, Long.MAX_VALUE, Long.MAX_VALUE - 60, 0xFFFFFFFFL, 1L shl 32)) {
            val f = tmp.newFile()
            f.writeBytes(good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putLong(end + field, value) })
            assertThrows("$field = $value", IOException::class.java) { open(f) {} }
        }
    }

    /** Whatever is wrong with a zip, it's an [IOException] the player gets an answer to, or files whose checksums are right. */
    @Test fun `survives any damage`() {
        val small = Random(2).nextBytes(400)
        val whole = listOf(zip("Game/a.dat" to small, "Game/b.txt" to "words ".repeat(90).toByteArray()).readBytes(), large(small))
        val random = Random(3)
        val f = tmp.newFile()
        repeat(6000) { round ->
            val bytes = whole[round % 2].copyOf()
            val changed = if (round % 5 == 0) bytes.copyOf(random.nextInt(bytes.size)) else bytes.also { b ->
                repeat(1 + random.nextInt(4)) {
                    // Mostly in the list and the end mark, where the numbers are.
                    val at = if (random.nextInt(4) == 0) random.nextInt(b.size) else b.size - 1 - random.nextInt(minOf(b.size, 260))
                    b[at] = listOf(0, 1, 0x7F, 0x80, 0xFF, random.nextInt(256))[random.nextInt(6)].toByte()
                }
            }
            f.writeBytes(changed)
            try {
                open(f) { z -> for (e in z.entries) z.open(e).use { it.readBytes() } }
            } catch (_: IOException) {
            } catch (e: Throwable) {
                throw AssertionError("round $round", e)
            }
        }
    }

    /** The form zips over 4 GB use, on a small one. */
    @Test fun `reads the large zip form`() {
        val f = tmp.newFile().apply { writeBytes(large()) }
        open(f) { assertArrayEquals(noise, it.bytes("big.dat")) }
    }

    private fun large(noise: ByteArray = this.noise): ByteArray {
        val name = "big.dat".toByteArray()
        val crc = CRC32().apply { update(noise) }.value.toInt()
        val b = ByteBuffer.allocate(noise.size + 1000).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x04034B50).put(ByteArray(10)).putInt(crc).putInt(-1).putInt(-1).putShort(name.size.toShort()).putShort(0).put(name).put(noise)
        val list = b.position()
        b.putInt(0x02014B50).putShort(45).putShort(45).putShort(0).putShort(0).putInt(0).putInt(crc).putInt(-1).putInt(-1)
            .putShort(name.size.toShort()).putShort(28).putShort(0).putShort(0).putShort(0).putInt(0).putInt(-1).put(name)
            .putShort(1).putShort(24).putLong(noise.size.toLong()).putLong(noise.size.toLong()).putLong(0)
        val end = b.position()
        b.putInt(0x06064B50).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0).putLong(1).putLong(1).putLong((end - list).toLong()).putLong(list.toLong())
        b.putInt(0x07064B50).putInt(0).putLong(end.toLong()).putInt(1)
        b.putInt(0x06054B50).putShort(0).putShort(0).putShort(-1).putShort(-1).putInt(-1).putInt(-1).putShort(0)
        return b.array().copyOf(b.position())
    }

    @Test fun `part of a file can be read on its own`() {
        open(zip("a.dat" to noise)) { z ->
            val listing = Listing(z.entries.map { SourceFile(it.path, it.size, it.crc) }, { p -> z.open(z.entries.first { it.path == p }) })
            val file = listing.files.single()
            assertArrayEquals(noise.copyOfRange(100_000, 100_016), listing.read(file, 100_000, 16))
            assertEquals(5, listing.read(file, 299_995, 16).size)
            assertEquals(0, listing.read(file, 400_000, 16).size)
        }
    }
}
