package dev.porthub.ui

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.diagnostics.IssueLink
import dev.porthub.diagnostics.KeptReport
import dev.porthub.diagnostics.ProblemType
import dev.porthub.diagnostics.ReportDraft
import dev.porthub.diagnostics.SentReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ReportPage { MAIN, READ, GITHUB, SEND, SENT }

/** Goes through a report before anything is done with it. Shown over whatever screen is open. Nothing is sent before the player says so, for each report. */
@Composable
fun ReportDialog() {
    val s = PortHubApp.services
    val draft by s.actions.reportDraft.collectAsStateWithLifecycle()
    val old by s.actions.openReport.collectAsStateWithLifecycle()
    draft?.let { d -> androidx.compose.runtime.key(d.made) { Review(d, null) { s.actions.closeReport() } } }
        ?: old?.let { r -> androidx.compose.runtime.key(r.id) { Review(ReportDraft(r.about, emptyList(), r.made, r.play), r) { s.actions.closeReport() } } }
}

@Composable
private fun Review(draft: ReportDraft, old: KeptReport?, close: () -> Unit) {
    val s = PortHubApp.services
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var words by rememberSaveable { mutableStateOf("") }
    var without by remember { mutableStateOf(emptySet<String>()) }
    var page by remember { mutableStateOf(ReportPage.MAIN) }
    var said by remember { mutableStateOf<String?>(null) }
    var kept by remember { mutableStateOf(old) }
    var type by rememberSaveable { mutableStateOf(draft.facts?.guess) }
    // The one that goes to the server. Changing the words afterwards makes another report, but doesn't send it again.
    var sent by remember { mutableStateOf(old) }
    var busy by remember { mutableStateOf(false) }
    val sending = s.reportSending
    val sendId = rememberSaveable { draft.facts?.play?.id ?: java.util.UUID.randomUUID().toString() }
    val text by produceState(old?.text, words, without) {
        if (old == null) { value = null; value = withContext(Dispatchers.Default) { draft.text(words, without) } }
    }

    /** Every way out keeps the same text, once. */
    fun use(done: suspend (String) -> String?) {
        val t = text ?: return
        scope.launch {
            said = try {
                if (kept?.text != t) kept = withContext(Dispatchers.IO) { s.reports.keep(draft.about, t, draft.play) }
                done(t)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                e.message ?: "That didn't work"
            }
        }
    }
    /** [work] talks to the server; what it returns is said. */
    fun server(work: suspend (dev.porthub.diagnostics.ReportSending) -> String?) {
        if (sending == null || busy) return
        busy = true
        // Not the dialog's own scope: closing it doesn't stop what the player asked for.
        val job = s.appScope.async { work(sending) }
        scope.launch {
            said = try { job.await() } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is java.io.IOException && e !is java.net.UnknownHostException) e.message ?: "That didn't work" else "The server can't be reached. Try again later."
            }
            sent?.id?.let { id -> sent = withContext(Dispatchers.IO) { s.reports[id] } }
            busy = false
        }
    }
    // Each page has its own place, so the next one starts at its top.
    val scrolls = remember { ReportPage.entries.associateWith { androidx.compose.foundation.ScrollState(0) } }
    PanelDialog({ if (page == ReportPage.MAIN) close() else page = ReportPage.MAIN }, scrolls.getValue(page)) {
        when (page) {
            ReportPage.READ -> ReadContent(text.orEmpty()) { page = ReportPage.MAIN }
            ReportPage.SENT -> ReadContent(sent?.payload?.let(SentReport::readable).orEmpty(), "What goes to the server") { page = ReportPage.MAIN }
            ReportPage.SEND -> {
                val json = remember(words, type) { draft.facts?.report(sendId, words, type)?.json().orEmpty() }
                SendContent(draft.play, type, { type = it }, json, onSend = {
                    page = ReportPage.MAIN
                    val t = text
                    if (t != null && json.isNotEmpty()) server { by ->
                        said = "Sending\u2026"
                        val r = s.reports.keep(draft.about, t, draft.play)
                        kept = r; sent = r
                        by.send(r.id, json)
                        null
                    }
                }) { page = ReportPage.MAIN }
            }
            ReportPage.GITHUB -> GitHubContent({
                page = ReportPage.MAIN
                use { t ->
                    clipboard.setText(AnnotatedString(t))
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(IssueLink.of(draft.about, t))))
                    "The report is copied. Paste it into the issue on GitHub."
                }
            }) { page = ReportPage.MAIN }
            ReportPage.MAIN -> ReportContent(
                draft, words, { words = it.take(ReportDraft.MAX_WORDS) }, without, { id, on -> without = if (on) without - id else without + id },
                bytes = text?.toByteArray()?.size?.toLong(), said = said, old = old != null,
                onRead = { page = ReportPage.READ }, onGitHub = { page = ReportPage.GITHUB },
                onShare = {
                    use { t ->
                        val uri = withContext(Dispatchers.IO) { s.actions.shareableReport(t) }
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, (if (draft.play) "How it runs: " else "PortHub report: ") + draft.about)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        send.clipData = ClipData.newRawUri(null, uri)
                        ctx.startActivity(Intent.createChooser(send, "Share the report")); null
                    }
                },
                onCopy = { use { t -> clipboard.setText(AnnotatedString(t)); "Copied" } },
                onSave = { use { t -> withContext(Dispatchers.IO) { s.actions.saveReport(draft.about, t) } } },
                onDelete = { old?.let { r -> scope.launch { withContext(Dispatchers.IO) { s.reports.delete(r.id) }; close() } } },
                onClose = close,
                sending = if (sending == null) null else SendRow(
                    sent?.takeIf { it.payload != null }, canSend = draft.facts != null && text != null && !busy, busy = busy,
                    onSend = { said = null; page = ReportPage.SEND }, onRead = { page = ReportPage.SENT },
                    onTakeBack = {
                        val r = sent
                        if (r != null) server { by ->
                            by.takeBack(r.id)
                            if (!r.waits) "Deleted from the server. It's still on this device." else "It won't be sent."
                        }
                    },
                ),
            )
        }
    }
}

@Composable
internal fun ReportContent(
    draft: ReportDraft, words: String, onWords: (String) -> Unit, without: Set<String>, onPart: (String, Boolean) -> Unit, bytes: Long?, said: String?, old: Boolean,
    onRead: () -> Unit, onGitHub: () -> Unit, onShare: () -> Unit, onCopy: () -> Unit, onSave: () -> Unit, onDelete: () -> Unit, onClose: () -> Unit,
    sending: SendRow? = null,
) {
    val ctx = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(if (draft.play) "How it runs" else if (old) "Report" else "Report a problem", style = MaterialTheme.typography.titleLarge)
        Text(draft.about + if (old) " / ${dated(draft.made)}" else "", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
    }
    if (!old) {
        OutlinedTextField(words, onWords, Modifier.fillMaxWidth(), label = { Text(if (draft.play) "Anything to add? (optional)" else "What went wrong? (optional)") }, minLines = 2, maxLines = 6)
        GroupLabel("What's in it")
        Column {
            for (p in draft.parts) if (p.text.isNotBlank()) Row(
                Modifier.fillMaxWidth().focusRing(Corner, 2.dp).clip(Corner)
                    .toggleable(p.required || p.id !in without, enabled = !p.required, role = Role.Switch) { onPart(p.id, it) }
                    .heightIn(min = 52.dp).padding(horizontal = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(p.title, fontWeight = FontWeight.SemiBold)
                    Text(if (p.required) "Always included" else Formatter.formatShortFileSize(ctx, p.text.toByteArray().size.toLong()), style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
                }
                if (!p.required) Switch(p.id !in without, null)
            }
        }
    }
    val ready = bytes != null
    PanelButton("Read the whole report" + (bytes?.let { "  (${Formatter.formatShortFileSize(ctx, it)})" } ?: ""), onRead, enabled = ready)
    Text(
        "PortHub sends nothing by itself. Account names, addresses and names of your own files are taken out, but read it before you share it.",
        style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle,
    )
    sending?.let { SendButtons(it) }
    if (!draft.play) PanelButton("Open a GitHub issue", onGitHub, primary = sending == null, enabled = ready)
    else if (sending == null) Text("PortHub can't collect these yet. You can share it with whoever makes the port, and it stays on this device.", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelButton("Share", onShare, Modifier.weight(1f), enabled = ready)
        PanelButton("Copy", onCopy, Modifier.weight(1f), enabled = ready)
        PanelButton("Save", onSave, Modifier.weight(1f), enabled = ready)
    }
    // Below the buttons, so that they stay where they are.
    said?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PanelColors.good) }
    if (old) PanelButton(if (sending?.report?.maybeThere == true) "Delete it from this device only" else "Delete this report", onDelete)
    PanelButton("Close", onClose)
}

@Composable
internal fun GitHubContent(onOpen: () -> Unit, onBack: () -> Unit) {
    Text("GitHub issues are public", style = MaterialTheme.typography.titleLarge)
    Text("Anyone can read what you post there, and copies can stay around after you delete it. You need a GitHub account.")
    Text("Your browser opens with the start of the report filled in. The whole report is copied, so you can paste it in. Nothing is posted until you submit it there.")
    PanelButton("Copy and open GitHub", onOpen, primary = true)
    PanelButton("Back", onBack)
}

/** What the report's page says and offers about sending. [report]: the one sent, or on its way. */
internal class SendRow(
    val report: KeptReport?, val canSend: Boolean, val busy: Boolean, val onSend: () -> Unit, val onRead: () -> Unit, val onTakeBack: () -> Unit,
)

/** Where [r] stands with the server. */
internal fun sendState(r: KeptReport): String? = when {
    r.sent -> "Sent. The server keeps it for 30 days."
    r.waits && r.tries > 0 -> "The server can't take it right now. PortHub tries again while it's open. You can also share or save it."
    r.waits -> "Waiting to be sent."
    r.maybeThere -> "It won't be sent again, but the server may have it."
    else -> r.problem
}

@Composable
private fun SendButtons(row: SendRow) {
    val r = row.report
    if (r != null) sendState(r)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = if (r.sent) PanelColors.good else PanelColors.subtle) }
    if (r == null || !(r.sent || r.waits || r.maybeThere)) {
        if (row.canSend || row.busy) PanelButton(if (r?.problem == null) "Send it to PortHub" else "Send it again", row.onSend, primary = true, enabled = row.canSend)
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelButton("See what is sent", row.onRead, Modifier.weight(1f))
        PanelButton(if (r.waits) "Don't send it" else "Delete it from the server", row.onTakeBack, Modifier.weight(1f), enabled = !row.busy)
    }
}

/** What sending means, and everything that would be sent. The button on this page is the player's consent, so a change to what it says needs a new [SentReport.CONSENT]. */
@Composable
internal fun SendContent(play: Boolean, type: ProblemType?, onType: (ProblemType) -> Unit, json: String, onSend: () -> Unit, onBack: () -> Unit) {
    Text("Send this report?", style = MaterialTheme.typography.titleLarge)
    Text(
        if (play) "It helps other players. Once somebody has checked it, PortHub can show everyone your answers with the port's version, the device model and its graphics chip. Your note isn't shown."
        else "It helps PortHub's maintainer find the problem. It can be copied into an issue on GitHub that only maintainers see. Logs aren't sent: Share and Save include them.",
    )
    Text("It goes to PortHub's report server at Cloudflare, which sees your network address, as every website does. PortHub's part keeps a scrambled form of it for a day, against floods of reports.")
    Text("The report is deleted after 30 days, and only counts stay. Until then you can delete it yourself: open it under About & diagnostics." + if (play) " Answers already shown to players stay, without the random id." else " It's then taken out of the issue too, but GitHub keeps the issue's earlier versions, which only maintainers can see.")
    if (!play) {
        GroupLabel("What is it about?")
        Chips(ProblemType.entries, { it.label }, { it == type }, onType)
    }
    GroupLabel("Everything that is sent")
    val pieces = remember(json) { SentReport.readable(json).lines().chunked(8).map { it.joinToString("\n") } }
    Column(Modifier.fillMaxWidth().background(PanelColors.item, Corner).padding(vertical = 6.dp)) {
        for (p in pieces) Text(p, Modifier.fillMaxWidth().focusRing(Corner, 2.dp).focusable().padding(horizontal = 10.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
    val ready = play || type != null
    if (!ready) Text("Choose what it's about first.", color = PanelColors.subtle)
    PanelButton("Send", onSend, primary = true, enabled = ready)
    PanelButton("Back", onBack)
}

/** The report in pieces a D-pad can step through. */
@Composable
internal fun ReadContent(text: String, title: String = "The whole report", onBack: () -> Unit) {
    val pieces = remember(text) { text.lines().chunked(8).map { it.joinToString("\n") } }
    Text(title, style = MaterialTheme.typography.titleLarge)
    PanelButton("Back", onBack)
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).background(PanelColors.item, Corner)) {
        items(pieces) {
            Text(it, Modifier.fillMaxWidth().focusRing(Corner, 2.dp).focusable().padding(horizontal = 10.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}

private fun dated(ms: Long) = DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

/** The reports made lately, and a new one about PortHub itself. */
@Composable
internal fun ReportRows() {
    val s = PortHubApp.services
    val open by s.actions.openReport.collectAsStateWithLifecycle()
    val draft by s.actions.reportDraft.collectAsStateWithLifecycle()
    FlatRow("Report a problem with PortHub", "For a game, use the menu on its page") { s.actions.reviewAppReport() }
    val made by produceState(emptyList<KeptReport>(), open, draft) { value = withContext(Dispatchers.IO) { s.reports.all() } }
    for (r in made) FlatRow((if (r.play) "How it runs: " else "Report: ") + r.about, "Made ${dated(r.made)}. " + (r.takeIf { s.reportSending != null || it.maybeThere }?.let(::sendState) ?: "Kept on this device for 7 days")) { s.actions.openReport(r) }
}
