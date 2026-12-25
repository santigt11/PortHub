package dev.porthub.work

import dev.porthub.JobState
import dev.porthub.WorkNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class DownloadsTest {
    private fun test(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    // ------------------------------------------------------------------- turns

    @Test fun `they go in the order they asked, and hear how many are ahead`() = test {
        val turns = Turns(1)
        val go = List(3) { CompletableDeferred<Unit>() }
        val started = mutableListOf<Int>()
        val heard = mutableListOf<Int>()
        val jobs = List(3) { i -> launch { turns.take({ if (i == 2) heard += it }) { started += i; go[i].await() } }.also { yield() } }
        yield()
        assertEquals(listOf(0), started)
        go[0].complete(Unit); jobs[0].join(); yield()
        assertEquals(listOf(0, 1), started)
        go[1].complete(Unit); go[2].complete(Unit); jobs.joinAll()
        assertEquals(listOf(0, 1, 2), started)
        assertEquals(listOf(1, 0), heard)
    }

    @Test fun `one asked for earlier goes ahead of later ones, whichever got in line first`() = test {
        val turns = Turns(1)
        val go = CompletableDeferred<Unit>()
        val started = mutableListOf<Int>()
        val first = launch { turns.take(since = 9) { go.await() } }; yield()
        val rest = listOf(3, 1, 2).map { i -> launch { turns.take(since = i.toLong()) { started += i } }.also { yield() } }
        go.complete(Unit); first.join(); rest.joinAll()
        assertEquals(listOf(1, 2, 3), started)
    }

    @Test fun `one that leaves the queue, fails or is stopped gives its turn away`() = test {
        val turns = Turns(1)
        val first = launch { turns.take { awaitCancellation() } }; yield()
        val second = launch { turns.take { error("must not run") } }; yield()
        val ran = CompletableDeferred<Unit>()
        val third = launch { turns.take { ran.complete(Unit) } }; yield()
        second.cancelAndJoin()
        assertFalse(ran.isCompleted)
        first.cancelAndJoin(); third.join()
        assertTrue(ran.isCompleted)
        assertThrows(IllegalStateException::class.java) { runBlocking { turns.take { error("x") } } }
        turns.take { }
    }

    @Test fun `raising the limit starts the next, and it never runs more`() = test {
        val turns = Turns(1)
        val now = AtomicInteger(); val most = AtomicInteger()
        val go = CompletableDeferred<Unit>()
        val jobs = List(5) { launch { turns.take { most.accumulateAndGet(now.incrementAndGet(), ::maxOf); go.await(); now.decrementAndGet() } } }
        yield(); yield()
        assertEquals(1, now.get())
        turns.limit = 3; yield(); yield()
        assertEquals(3, now.get())
        go.complete(Unit); jobs.joinAll()
        assertEquals(3, most.get())
        // Many threads at once, with some cancelled on the way in.
        val busy = AtomicInteger(); val peak = AtomicInteger()
        coroutineScope {
            List(400) { i -> launch(Dispatchers.Default) { turns.take { peak.accumulateAndGet(busy.incrementAndGet(), ::maxOf); try { yield() } finally { busy.decrementAndGet() } } }.also { if (i % 3 == 0) it.cancel() } }.joinAll()
        }
        assertTrue(peak.get() <= 3)
        List(3) { async { turns.take { it } } }.forEach { it.await() }
    }

    // -------------------------------------------------------------------- holds

    @Test fun `what holds downloads`() {
        fun of(online: Boolean = true, metered: Boolean = false, wifiOnly: Boolean = true, percent: Int? = 80, charging: Boolean = false, was: Hold? = null) =
            Hold.of(online, metered, wifiOnly, percent, charging, was)
        assertNull(of())
        assertEquals(Hold.MOBILE, of(metered = true))
        assertNull(of(metered = true, wifiOnly = false))
        assertEquals(Hold.OFFLINE, of(online = false))
        assertEquals(Hold.BATTERY, of(percent = 10))
        assertNull(of(percent = 10, charging = true))
        assertNull(of(percent = 12))
        assertEquals("not back on right away", Hold.BATTERY, of(percent = 12, was = Hold.BATTERY))
        assertNull(of(percent = 15, was = Hold.BATTERY))
        assertNull("a TV box has none", of(percent = null))
    }

    @Test fun `a download waits, stops when the network goes, and carries on`() = test {
        val hold = MutableStateFlow<Hold?>(Hold.MOBILE)
        val why = mutableListOf<Hold>()
        var runs = 0
        val result = async {
            whileAllowed(hold, grace = 20, settle = 20, onHold = { why += it }) { runs++; if (runs == 1) awaitCancellation() else "done" }
        }
        yield()
        assertEquals(0, runs)
        hold.value = Hold.OFFLINE; yield(); yield()
        hold.value = null
        while (runs == 0) yield()
        hold.value = Hold.OFFLINE
        while (why.size < 3) kotlinx.coroutines.delay(5)
        hold.value = null
        assertEquals("done", result.await())
        assertEquals(2, runs)
        assertEquals(listOf(Hold.MOBILE, Hold.OFFLINE, Hold.OFFLINE), why)
    }

    @Test fun `a short drop doesn't stop it`() = test {
        val hold = MutableStateFlow<Hold?>(null)
        val go = CompletableDeferred<Unit>()
        var runs = 0
        val result = async { whileAllowed(hold, grace = 500, settle = 0, onHold = {}) { runs++; go.await() } }
        yield()
        hold.value = Hold.OFFLINE; kotlinx.coroutines.delay(20); hold.value = null; kotlinx.coroutines.delay(20)
        go.complete(Unit); result.await()
        assertEquals(1, runs)
    }

    @Test fun `a failure counts only when nothing was holding`() = test {
        val hold = MutableStateFlow<Hold?>(null)
        var runs = 0
        val lost = async {
            whileAllowed(hold, grace = 1_000, settle = 200, onHold = { hold.value = null }) {
                if (++runs == 1) { launch { kotlinx.coroutines.delay(20); hold.value = Hold.OFFLINE }; throw IOException("reset") } else "ok"
            }
        }
        assertEquals("ok", lost.await())
        val e = runCatching { whileAllowed<Unit>(hold, settle = 0, onHold = {}) { throw IOException("HTTP 500") } }.exceptionOrNull()
        assertEquals("HTTP 500", e?.message)
    }

    @Test fun `the player's cancel ends it`() = test {
        val hold = MutableStateFlow<Hold?>(null)
        for (start in listOf(null, Hold.OFFLINE)) {
            hold.value = start
            val job = async { whileAllowed(hold, grace = 5, settle = 5, onHold = {}) { awaitCancellation() } }
            yield(); job.cancelAndJoin()
            assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
        }
    }

    // -------------------------------------------------------------------- space

    private val gb = 1L shl 30
    private var free = mutableMapOf("int" to 20 * gb, "card" to 100 * gb)
    private val space = Space({ free.getValue(it.name) }, { it.name.hashCode().toLong() })
    private val int = File("int"); private val card = File("card")

    @Test fun `a running download keeps the space it still needs`() {
        space.claim("a", "A", int, 12 * gb)
        val e = assertThrows(IOException::class.java) { space.claim("b", "B", int, 10 * gb) }
        assertEquals("Not enough free storage: B needs 10.0 GB more to download, and 8.0 GB is free after what's downloading now. Free up some space and try again. What's downloaded is kept.", e.message)
        space.claim("b", "B", card, 10 * gb)
        free["int"] = 14 * gb; space.progress("a", 0.5f)
        assertEquals(8 * gb, space.freeFor("b", int))
        assertEquals("its own isn't counted against it", 14 * gb, space.freeFor("a", int))
        space.release("a")
        space.claim("b", "B", int, 10 * gb)
    }

    @Test fun `space for putting the game in place is a question, not a refusal`() {
        val e = assertThrows(TightSpace::class.java) { space.claim("a", "A", int, 12 * gb, later = 12 * gb, target = int) }
        assertEquals("A needs about 24.0 GB of internal storage: 12.0 GB to download and 12.0 GB to put it in place. 20.0 GB is free.", e.message)
        space.claim("a", "A", int, 12 * gb)
        space.release("a")
        space.claim("a", "A", card, 12 * gb, later = 12 * gb, target = int)
        assertThrows(TightSpace::class.java) { space.claim("c", "C", card, 30 * gb, later = 30 * gb, target = int) }
        assertThrows("too big for the download itself: asking has no use", IOException::class.java) { space.claim("d", "D", int, 30 * gb, 1, int) }
            .also { assertFalse(it is TightSpace) }
    }

    @Test fun `a download that's all here needs nothing`() {
        free["int"] = 10L shl 20
        space.claim("a", "A", int, 0)
    }

    // ------------------------------------------------------------- notification

    @Test fun `the notification follows the work, and keeps the device awake only for that`() {
        val setup = JobState("Setting up A", message = "Step 1 of 3")
        val note = WorkNote.of(mapOf("setup:a" to setup.copy(pausable = true), "dl:a" to JobState("Downloading A", 0.42f, "10 MB"), "setup:b" to setup))
        assertEquals(WorkNote("Downloading A", "10 MB · 1 more", 42, busy = true, pausable = true), note)
        assertFalse(WorkNote.of(mapOf("setup:a" to setup, "dl:a" to JobState("Downloading A", message = "Waiting for Wi-Fi", idle = true))).busy)
        assertFalse(WorkNote.of(mapOf("setup:a" to setup, "apk:a" to JobState("Building A", message = "Confirm the install in Android's dialog…"))).busy)
        assertTrue(WorkNote.of(mapOf("setup:a" to setup, "dl:b" to JobState("B", message = "x", idle = true), "apk:a" to JobState("Building A", message = "Compiling"))).let { it.busy && it.title == "Building A" })
    }
}
