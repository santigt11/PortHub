package dev.porthub.diagnostics

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread

class SentReportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val id = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val facts = SendFacts(
        "some-game", "v1.2", "0.4.2", "Pocket 5", "13", gpu = "Adreno (TM) 650", engine = "Unity 6000.0.73f1, 64-bit", step = "INSTALL", setup = "No room in /sdcard/Download/tax.pdf",
        crash = Trouble.of("java.lang.IllegalStateException: token=abc123\n\tat a.b.C.run(C.kt:31)\n\tat a.b.D.go(D.kt:9)"),
    )
    private val play = PlayReport(id, "Some Game", "Steam", "some-game", "Some port", "v1.2", PlayResult.PROBLEMS, null, listOf(PlayProblem.SOUND), "Pocket 5", android = "13", day = "2026-12-24")
    private fun fields(r: SentReport) = Json.parseToJsonElement(r.json()).jsonObject

    @Test fun onlyWhatFitsTheProblemIsSent() {
        val setup = fields(facts.report(id, " it stops \u202e", ProblemType.SETUP))
        assertEquals("setup", setup["type"]!!.jsonPrimitive.content); assertEquals("INSTALL", setup["step"]!!.jsonPrimitive.content)
        assertEquals("it stops", setup["words"]!!.jsonPrimitive.content); assertFalse("stack" in setup); assertFalse("tax.pdf" in setup.toString())
        val crash = fields(facts.report(id, "", ProblemType.CRASH))
        assertEquals("java.lang.IllegalStateException: token=[removed]", crash["error"]!!.jsonPrimitive.content)
        assertTrue("a.b.D.go" in crash["stack"]!!.jsonPrimitive.content); assertFalse("step" in crash); assertFalse("words" in crash); assertFalse("abc123" in crash.toString())
        val sound = fields(facts.report(id, "", ProblemType.SOUND))
        assertFalse("error" in sound || "stack" in sound || "step" in sound); assertFalse("null" in sound.toString())
        assertEquals(ProblemType.SETUP, facts.guess); assertEquals(ProblemType.CRASH, facts.copy(step = null).guess); assertNull(facts.copy(step = null, crash = null).guess)
    }

    @Test fun howItRunsHasNoErrorsInIt() {
        val sent = fields(facts.copy(play = play).report(id, "", null))
        assertEquals(setOf("v", "consent", "id", "kind", "port", "release", "app", "model", "android", "gpu", "engine", "result", "problems"), sent.keys)
    }

    @Test fun whatIsShownIsWhatIsSent() {
        val r = facts.report(id, "first\nsecond", ProblemType.CRASH); val shown = SentReport.readable(r.json())
        assertTrue(shown, "What you wrote:\nfirst\nsecond" in shown); assertTrue(shown, "Random id: $id" in shown)
        for ((name, value) in fields(r)) assertTrue(name, value.jsonPrimitive.content in shown)
    }

    @Test fun aLongReportIsCutToFit() {
        val long = facts.copy(crash = Trouble("an error ".repeat(100), (1..2000).joinToString("\n") { "\tat a.b.C.m$it(C.kt:$it)" }))
        val r = long.report(id, "\uD83D\uDE00\u6f22".repeat(4_000), ProblemType.CRASH)
        assertTrue(r.json().toByteArray().size <= SentReport.MAX_BYTES); assertTrue(r.error!!.length in 490..500); assertFalse(r.words!!.last().isHighSurrogate())
        assertTrue(r.stack == null || r.stack!!.endsWith(")"))
    }

    @Test fun crashesGiveTheirFirstLines() {
        assertEquals(Trouble("Signal: 11; Message: it broke", "  #00 pc 0012  libgame.so (a+1)\n  #01 pc 0013  libgame.so (b+1)"),
            Trouble.of(NativeCrash("11", "it broke", "UnityMain", 1, listOf("#00 pc 0012  libgame.so (a+1)", "#01 pc 0013  libgame.so (b+1)")).text()))
        val java = "java.lang.Error: x\n\tat a.B.c(B.kt:1)"
        assertEquals(Trouble("java.lang.Error: x", java), CrashText.trouble("Crash on thread \"main\" at 2026-12-24 01:02:03\n\n$java"))
        val exit = CrashText.trouble("PortHub crashed in native code at 2026-12-24 01:02:03.\nAndroid says: no details\nMemory (PSS): 12 MB\n\nSignal: 11\nCalls:\n  #00 pc 0012  liba.so (a+1)")
        assertEquals("PortHub crashed in native code. Signal: 11", exit.error); assertEquals("  #00 pc 0012  liba.so (a+1)", exit.stack)
        assertEquals(Trouble("PortHub was closed by Android to free memory."), CrashText.trouble("PortHub was closed by Android to free memory at 2026-12-24 01:02:03.\nAndroid says: no details\n"))
    }

    // ---- the sender

    /** Answers one request with [answer] and returns what was asked. */
    private fun once(answer: String, ask: (Gateway) -> Unit): String {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val got = StringBuilder()
            val t = thread {
                server.accept().use { c ->
                    val input = c.getInputStream()
                    while (!got.endsWith("\r\n\r\n")) got.append(input.read().toChar())
                    val size = Regex("Content-Length: (\\d+)", RegexOption.IGNORE_CASE).find(got)?.groupValues?.get(1)?.toInt() ?: 0
                    got.append(String(input.readNBytes(size)))
                    c.getOutputStream().write(answer.replace("\n", "\r\n").toByteArray())
                }
            }
            ask(Gateway("http://127.0.0.1:${server.localPort}/", OkHttpClient())); t.join(5_000)
            return got.toString()
        }
    }
    private fun answer(code: Int, body: String, head: String = "") = "HTTP/1.1 $code X\nConnection: close\n${head}Content-Length: ${body.length}\n\n$body"
    private val kept = KeptReport(id, "g", 0, "text", approved = true, payload = facts.report(id, "", ProblemType.SOUND).json())
    private fun send(answer: String): ReportSender.Answer { var a: ReportSender.Answer? = null; once(answer) { g -> a = runBlocking { g.send(kept) } }; return a!! }

    @Test fun everyAnswerMeansTheRightThing() {
        assertEquals(ReportSender.Answer.Taken, send(answer(200, """{"status":"accepted"}""")))
        assertEquals(ReportSender.Answer.Taken, send(answer(200, """{"status":"duplicate"}""")))
        assertEquals("a Wi-Fi sign-in page isn't a yes", ReportSender.Answer.Later(null), send(answer(200, "<html>Sign in</html>")))
        assertEquals("nor is a redirect", ReportSender.Answer.Later(null), send(answer(302, "", "Location: http://127.0.0.1:9/elsewhere\n")))
        assertEquals(ReportSender.Answer.Later(86_400_000), send(answer(503, """{"status":"off"}""", "Retry-After: 86400\n")))
        assertEquals(ReportSender.Answer.Later(null), send(answer(500, "oops")))
        assertEquals(ReportSender.Answer.Refused("The server refused it: port is not right"), send(answer(400, """{"status":"refused","reason":"port is not right"}""")))
        assertTrue("Update" in (send(answer(400, """{"status":"refused","reason":"consent is not right"}""")) as ReportSender.Answer.Refused).why)
    }

    @Test fun onlyThePayloadLeaves() {
        val asked = once(answer(200, """{"status":"accepted"}""")) { g -> runBlocking { g.send(kept) } }
        assertTrue(asked, asked.startsWith("POST /v1/reports HTTP/1.1")); assertTrue(asked.endsWith("\r\n\r\n" + kept.payload)); assertFalse("text" in asked)
    }

    @Test fun reportsNeverGoUnencrypted() { assertTrue(runCatching { Gateway("http://example.com", OkHttpClient()) }.isFailure); assertNotNull(Gateway("https://example.com", OkHttpClient())) }

    /** Against the real service: GATEWAY=http://127.0.0.1:<port>, from tools/gateway/test/serve.js. */
    @Test fun theRealGatewayTakesEveryKind() {
        val address = System.getenv("GATEWAY").orEmpty(); assumeTrue(address.isNotEmpty())
        val gateway = Gateway(address, OkHttpClient()); val queue = ReportQueue(File(tmp.root, "r")); val sending = ReportSending(queue, gateway)
        runBlocking {
            for (type in ProblemType.entries) assertSent(sending.send(queue.keep("g", "t").id, facts.report(UUID.randomUUID().toString(), "words", type).json()))
            val again = facts.copy(play = play).report(UUID.randomUUID().toString(), "note", null).json()
            val first = queue.keep("g", "t", true); assertSent(sending.send(first.id, again)); assertSent(sending.send(queue.keep("g", "t", true).id, again))
            sending.takeBack(first.id); queue[first.id]!!.let { assertFalse(it.sent || it.maybeThere || it.waits) }
            sending.takeBack(first.id); gateway.delete(first.id)
            val long = facts.copy(crash = Trouble("an error ".repeat(100), (1..2000).joinToString("\n") { "\tat a.b.C.m$it(C.kt:$it)" }))
            assertSent(sending.send(queue.keep("g", "t").id, long.report(UUID.randomUUID().toString(), "\uD83D\uDE00\u6f22".repeat(4_000), ProblemType.CRASH).json()))
            val old = sending.send(queue.keep("g", "t").id, facts.report(UUID.randomUUID().toString(), "", ProblemType.SOUND).copy(consent = 9).json())!!
            assertFalse(old.sent || old.approved || old.maybeThere); assertTrue(old.problem!!, "too old" in old.problem!!)
        }
    }
    private fun assertSent(r: KeptReport?) = assertTrue("$r", r != null && r.sent && r.maybeThere && r.problem == null)
}
