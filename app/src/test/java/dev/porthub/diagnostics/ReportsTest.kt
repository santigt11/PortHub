package dev.porthub.diagnostics

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ReportsTest {
    @get:Rule val tmp = TemporaryFolder()
    private var clock = 1_000_000L
    private val dir by lazy { File(tmp.root, "reports") }
    private val queue by lazy { ReportQueue(dir, { clock }, { 1.0 }) }
    private val sent = ArrayList<String>()
    private var answer: ReportSender.Answer = ReportSender.Answer.Taken
    private fun send() = runBlocking { queue.send { sent += it.id; answer } }

    private val draft = ReportDraft("Darkwood", listOf(
        ReportPart("about", "About", "PortHub 1", required = true), ReportPart("device", "Device", "Retroid"), ReportPart("log", "Log", "token=abc123 me@mail.com"), ReportPart("none", "Nothing", " "),
    ))

    @Test fun onlyWhatThePlayerLeftInIsInTheText() {
        assertEquals("About:\nPortHub 1", draft.text("", setOf("about", "device", "log")))
        val all = draft.text("  it crashed, write to me@mail.com or /sdcard/Download/tax.pdf ", emptySet())
        assertTrue(all, all.startsWith("What happened:\nit crashed"))
        for (secret in listOf("abc123", "me@mail.com", "tax.pdf", "Nothing")) assertFalse(all, secret in all)
        assertEquals("what was cleaned once stays as it was read", all, ReportCleaner.clean(all))
    }

    @Test fun nothingIsSentWithoutAYes() {
        val r = queue.keep("Darkwood", "text")
        assertNull(send()); assertEquals(0, sent.size)
        queue.approve(r.id, true, "{}"); queue.approve(r.id, false)
        assertNull(send()); assertEquals(0, sent.size)
        queue.approve(r.id, true, "{}"); assertNull(send()); assertNull(send())
        assertEquals(listOf(r.id), sent); assertTrue(queue.all().single().sent); assertEquals("text", queue.all().single().text)
    }

    @Test fun aReportOnTheServerStaysLongEnoughToDeleteItThere() {
        val r = queue.keep("a", "t"); queue.approve(r.id, true, "{1}"); assertTrue(queue[r.id]!!.waits)
        assertNull(send()); assertTrue(queue[r.id]!!.maybeThere)
        queue.approve(r.id, true, "{2}"); assertEquals("what was sent stays as it was", "{1}", queue[r.id]!!.payload)
        clock += 30 * 86_400_000L; repeat(ReportQueue.MAX + 5) { queue.keep("r$it", "t"); clock++ }
        assertTrue(queue[r.id]!!.sent); assertEquals(ReportQueue.MAX + 1, queue.all().size)
        queue.gone(r.id); assertNull(queue[r.id])
    }

    @Test fun aTryWithoutAnAnswerMayHaveArrived() {
        val r = queue.keep("a", "t"); queue.approve(r.id, true, "{}"); answer = ReportSender.Answer.Later(); send()
        queue.stop(r.id); queue[r.id]!!.let { assertTrue(it.maybeThere); assertFalse(it.waits) }
        clock += 3_600_000; assertNull(send()); assertEquals(1, sent.size)
    }

    @Test fun noReportGoesWithoutItsPayload() { val r = queue.keep("a", "t"); queue.approve(r.id, true); assertNull(send()); assertEquals(0, sent.size) }

    @Test fun aFailureWaitsLongerEachTime() {
        val r = queue.keep("a", "t"); queue.approve(r.id, true, "{}")
        answer = ReportSender.Answer.Later()
        assertEquals(clock + 60_000, send()); send(); assertEquals(1, sent.size)
        clock += 60_000; assertEquals(clock + 120_000, send())
        repeat(12) { clock = queue.all().single().nextTry; send() }
        assertEquals(6 * 3_600_000L, queue.all().single().nextTry - clock)
        clock = queue.all().single().nextTry; answer = ReportSender.Answer.Later(10 * 3_600_000L)
        assertEquals("the server's wait counts when it's longer", clock + 10 * 3_600_000L, send())
    }

    @Test fun aRefusedOneStopsAndAThrownErrorIsTriedAgain() {
        val r = queue.keep("a", "t"); queue.approve(r.id, true, "{}")
        assertEquals(clock + 60_000, runBlocking { queue.send { throw java.io.IOException("offline") } })
        clock += 60_000; answer = ReportSender.Answer.Refused("too large")
        assertNull(send()); assertEquals("too large", queue.all().single().problem); assertFalse(queue.all().single().approved)
    }

    @Test fun deletingWhileSendingSticks() {
        val a = queue.keep("a", "t"); clock++; val b = queue.keep("b", "t")
        queue.approve(a.id, true, "{}"); queue.approve(b.id, true, "{}")
        runBlocking { queue.send { sent += it.id; queue.delete(a.id); queue.delete(b.id); ReportSender.Answer.Taken } }
        assertEquals(1, sent.size); assertEquals(0, queue.all().size)
    }

    @Test fun oldBrokenAndTooManyGo() {
        val first = queue.keep("old", "t")
        clock += 1000; repeat(ReportQueue.MAX) { queue.keep("r$it", "t"); clock++ }
        assertEquals(ReportQueue.MAX, queue.all().size); assertFalse(File(dir, "${first.id}.json").exists())
        File(dir, "x.json").writeText("{cut"); assertEquals(ReportQueue.MAX, queue.all().size)
        clock += ReportQueue.KEEP_MS + 1; assertEquals(0, queue.all().size); assertEquals(0, dir.list()!!.size)
    }

    @Test fun aCrashReportComesApart() {
        val (why, log) = CrashText.split("PortHub 1 on A B, Android 13\nCrash at 1\n\nat x.y\n\nPortHub's log before that:\nline")
        assertEquals("Crash at 1\n\nat x.y", why); assertEquals("line", log)
        assertEquals("odd" to null, CrashText.split("odd"))
    }

    @Test fun theLinkStaysShortAndSaysToPaste() {
        val short = IssueLink.of("Darkwood & more", "a b\nc")
        assertEquals("https://github.com/PepePondo/PortHub/issues/new?title=Darkwood%20%26%20more%3A%20&body=a%20b%0Ac", short)
        val long = IssueLink.of("x", (1..5000).joinToString("\n") { "line $it é" })
        assertTrue(long.length <= 6_000); assertTrue("Paste%20it%20here" in long)
        assertTrue(IssueLink.of("x", "y".repeat(100_000)).length <= 6_000)
    }
}
