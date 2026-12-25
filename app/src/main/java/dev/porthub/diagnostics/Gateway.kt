package dev.porthub.diagnostics

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Talks to the report gateway (tools/gateway) at [address]. Only for reports the player approved. */
class Gateway(address: String, http: OkHttpClient) : ReportSender {
    private val base: HttpUrl = address.trimEnd('/').toHttpUrl().also {
        require(it.isHttps || it.host in setOf("127.0.0.1", "localhost")) { "Reports only go over an encrypted connection" }
    }
    /** Without redirects: a report goes to this address or nowhere. */
    private val http = http.newBuilder().callTimeout(30, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()

    private class Said(val code: Int, val status: String?, val reason: String?, val retryAfter: Long?)

    override suspend fun send(report: KeptReport): ReportSender.Answer {
        val said = ask(Request.Builder().url(url()).post(requireNotNull(report.payload).toRequestBody("application/json".toMediaType())).build())
        return when {
            said.code == 200 && said.status in setOf("accepted", "duplicate") -> ReportSender.Answer.Taken
            said.code in setOf(400, 413) && said.status == "refused" -> ReportSender.Answer.Refused(
                if (said.reason?.startsWith("consent") == true || said.reason?.startsWith("v ") == true) "This PortHub is too old to send reports. Update it first." else "The server refused it: ${said.reason ?: "no reason given"}"
            )
            // Also whatever a Wi-Fi sign-in page answers.
            else -> ReportSender.Answer.Later(said.retryAfter?.times(1000))
        }
    }

    /** Deletes the report with [id] there. It counts as done too when the server doesn't have it (any more). */
    suspend fun delete(id: String) {
        val said = ask(Request.Builder().url(url(id)).delete().build())
        if (!(said.code == 200 && said.status == "deleted") && !(said.code == 404 && said.status == "refused")) throw IOException("The server couldn't be asked to delete it. Try again later.")
    }

    private fun url(id: String? = null) = base.newBuilder().addPathSegments("v1/reports").apply { if (id != null) addPathSegment(id) }.build()

    private suspend fun ask(request: Request): Said = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { r ->
            val body = runCatching { Json.parseToJsonElement(r.peekBody(4_096).string()).jsonObject }.getOrNull()
            fun field(name: String) = runCatching { body?.get(name)?.jsonPrimitive?.contentOrNull }.getOrNull()?.take(200)
            Said(r.code, field("status"), field("reason"), r.header("Retry-After")?.toLongOrNull()?.coerceIn(0, 7 * 86_400))
        }
    }
}

/** Sends approved reports while PortHub is open, one after the other, and tries again when it's time. */
class ReportSending(private val queue: ReportQueue, private val gateway: Gateway) {
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private var running: Job? = null

    /** Keeps going until [scope] ends. Starts a little later, when PortHub itself is up. */
    @Synchronized fun start(scope: CoroutineScope) {
        if (running == null) running = scope.launch(Dispatchers.IO) { delay(20_000); work() }
    }

    private suspend fun work() {
        while (true) {
            val next = queue.send(gateway)
            if (next == null) wake.receive() else withTimeoutOrNull((next - System.currentTimeMillis()).coerceAtLeast(1_000)) { wake.receive() }
        }
    }

    /** The player agreed to send [json] as the report [id]. Tries once at once, and says how that went. Null: the report is gone. */
    suspend fun send(id: String, json: String): KeptReport? = withContext(Dispatchers.IO) {
        queue.approve(id, true, json)
        queue.send(gateway)
        wake.trySend(Unit)
        queue[id]
    }

    /** Takes [id] back: it isn't sent any more, and deleted there if it may have arrived. Throws when the server can't be asked. */
    suspend fun takeBack(id: String) = withContext(Dispatchers.IO) {
        queue.stop(id)
        val r = queue[id] ?: return@withContext
        if (r.maybeThere) { gateway.delete(requireNotNull(r.payloadId)); queue.gone(id) }
    }
}
