package dev.porthub.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class GameRunsTest {
    /** Just enough of a protocol buffer writer. */
    private class Proto {
        val out = ByteArrayOutputStream()
        fun number(v: Long) { var x = v; while (x and 0x7fL.inv() != 0L) { out.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        fun put(field: Int, v: Long) = apply { number(field.toLong() shl 3); number(v) }
        fun put(field: Int, v: ByteArray) = apply { number((field.toLong() shl 3) or 2); number(v.size.toLong()); out.write(v) }
        fun put(field: Int, v: String) = put(field, v.toByteArray())
        fun put(field: Int, v: Proto) = put(field, v.out.toByteArray())
    }

    private fun thread(id: Long, name: String, function: String) = Proto().put(1, id).put(2, Proto().put(1, id).put(2, name)
        .put(3, Proto().put(1, "x0").put(2, -1L)).put(5, Proto().put(3, 4096).put(4, "SECRET MEMORY"))
        .put(4, Proto().put(1, 0x1234).put(2, -1L).put(4, function).put(5, 16).put(6, "/data/app/~~a==/dev.game-b==/lib/arm64/libgame.so").put(8, "abc123")))

    private val tombstone = Proto().put(1, 1).put(2, "vendor/fingerprint").put(5, 77).put(6, 80)
        .put(10, Proto().put(1, 11).put(2, "SIGSEGV").put(3, 1).put(4, "SEGV_MAPERR").put(8, 1).put(9, 0x10))
        .put(14, "it broke").put(15, Proto().put(1, "null pointer dereference"))
        .put(16, thread(77, "main", "wrong")).put(16, thread(80, "UnityMain", "Player::Draw()"))
        .put(18, Proto().put(1, "main").put(2, "SECRET LOG"))

    @Test fun aTombstoneGivesTheCrashedThreadAndNothingPrivate() {
        val crash = NativeCrash.fromTombstone(tombstone.out.toByteArray())!!
        assertEquals("11 (SIGSEGV), code SEGV_MAPERR, address 0x10", crash.signal)
        assertEquals("it broke; null pointer dereference", crash.message)
        assertEquals("UnityMain", crash.thread)
        assertEquals(77, crash.pid)
        assertEquals("#00 pc 0000000000001234  /data/app/~~a==/dev.game-b==/lib/arm64/libgame.so (Player::Draw()+16) (BuildId: abc123)", crash.frames.single())
        val report = ReportCleaner.clean(crash.text())
        assertFalse("SECRET" in report || "wrong" in report || "fingerprint" in report)
        assertTrue(report, "libgame.so (Player::Draw()+16) (BuildId: abc123)" in report)
    }

    @Test fun damagedTombstonesAreLeftOut() {
        val whole = tombstone.out.toByteArray()
        for (n in 0 until whole.size) NativeCrash.fromTombstone(whole.copyOf(n))
        assertNull(NativeCrash.fromTombstone(whole.copyOf(whole.size - 3)))
        assertNull(NativeCrash.fromTombstone("*** *** ***\nplain text".toByteArray()))
        assertNull(NativeCrash.fromTombstone(ByteArray(0)))
        assertNull(NativeCrash.fromTombstone(ByteArray(40) { -1 }))
    }

    @Test fun beforeAndroid12TheLogHasTheCrash() {
        fun line(s: String) = "12-23 09:00:00.000 F/DEBUG   (  123): $s\n"
        val old = line("*** *** *** ***") + line("pid: 1, tid: 1, name: old  >>> dev.game <<<") + line("signal 6 (SIGABRT), code -1 (SI_QUEUE), fault addr --------")
        val log = old + line("*** *** *** ***") + line("Build fingerprint: 'x'") + line("pid: 77, tid: 80, name: Unity Main  >>> dev.game <<<") +
            line("signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x10") + line("Abort message: 'it broke'") +
            line("    x0  0000000000000000  x1  00000000deadbeef") + line("backtrace:") + line("      #00 pc 0000000000001234  /system/lib64/libc.so (abort+16) (BuildId: abc)")
        val crash = NativeCrash.fromLog(log)!!
        assertEquals(NativeCrash("11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x10", "it broke", "Unity Main", 77,
            listOf("#00 pc 0000000000001234  /system/lib64/libc.so (abort+16) (BuildId: abc)")), crash)
        assertNull(NativeCrash.fromLog(""))
        assertNull(NativeCrash.fromLog("nothing here"))
    }

    @Test fun aHangShowsOnlyTheMainThread() {
        val trace = "Cmd line: dev.game\n\n\"main\" prio=5 tid=1 Native\n  | group=\"main\"\n  at a.b.C.wait(C.java:3)\n\n\"other\" prio=5\n  at x.y\n"
        assertEquals("\"main\" prio=5 tid=1 Native\n  at a.b.C.wait(C.java:3)", NativeCrash.mainThread(trace))
        assertNull(NativeCrash.mainThread("nothing"))
    }

    private val native = NativeCrash("11 (SIGSEGV), code SEGV_MAPERR", null, "main", 20, emptyList())

    @Test fun theCrashIsFoundInTheRunBeforeTheLast() {
        val runs = GameRuns(listOf(GameRun(5000, 30, ""), GameRun(1000, 20, "fps=60")),
            listOf(GameExit(9000, 30, 10, 0, 0, ""), GameExit(4000, 20, GameExit.NATIVE, 11, 2048, "crash")), native = native)
        assertEquals(1, runs.crashed)
        val text = runs.text()
        assertTrue(text, "with fps=60: it crashed in native code (crash)" in text && "using 2 MB" in text && "Signal: 11" in text)
        assertEquals(10, runs.exitOf(runs.runs[0])?.reason)
        assertTrue(text, "it was closed by the player or an update" in text)
    }

    @Test fun aProcessNumberUsedAgainIsntTheSameRun() {
        val runs = GameRuns(listOf(GameRun(50_000, 20, ""), GameRun(1000, 20, "")), listOf(GameExit(4000, 20, GameExit.NATIVE, 11, 0, "")), native = native)
        assertNull(runs.exitOf(runs.runs[0]))
        assertEquals(1, runs.crashed)
        assertTrue("how it ended isn't known" in runs.text())
    }

    @Test fun onAndroid10OnlyTheGamesOwnNotesTell() {
        val java = GameRuns(listOf(GameRun(1000, 20, "")), emptyList(), java = GameRuns.java("2000 20\nThread: main\njava.lang.Error: x"))
        assertEquals(0, java.crashed)
        assertTrue("java.lang.Error: x" in java.text())
        assertEquals(0, GameRuns(listOf(GameRun(1000, 20, "")), emptyList(), native = native).crashed)
        assertNull(GameRuns(listOf(GameRun(1000, 21, "")), emptyList(), native = native).crashed)
        assertEquals("", GameRuns(emptyList(), emptyList()).text())
    }

    @Test fun notesThatMakeNoSenseAreSkipped() {
        assertEquals(GameRun(5, 6, "safe mode"), GameRuns.run("5 6 safe mode"))
        assertEquals(GameRun(5, 6, ""), GameRuns.run("5 6 "))
        for (bad in listOf("", "x", "5", "5 x")) assertNull(GameRuns.run(bad))
        assertNull(GameRuns.java("5 6"))
        assertNull(GameRuns.java(""))
    }
}
