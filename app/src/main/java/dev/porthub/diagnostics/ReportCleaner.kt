package dev.porthub.diagnostics

import java.util.concurrent.CopyOnWriteArraySet

/**
 * Takes private details out of text that may leave the device: PortHub's own log, crash reports and game reports all go
 * through here, and nothing else decides what's private. It removes too much rather than too little.
 *
 * Every pattern has to stay quick on a line of any length, because games write what they like into their logs: no part
 * may start matching in the middle of a word it already gave up on.
 */
object ReportCleaner {
    private val names = CopyOnWriteArraySet<String>()

    /** Account names of the signed-in stores. Kept for as long as PortHub runs, so signing out doesn't bring one back. */
    fun hide(name: String?) { if (name != null && name.trim().length >= 3) names += name.trim() }

    private class Rule(pattern: String, val replace: (MatchResult) -> String) { val regex = Regex(pattern) }

    private const val END = """[^\n\t"'<>|]*?(?=: |[\n\t"'<>|]|$)"""
    private const val STORAGE = """/storage/emulated/\d+|/data/media/\d+|/sdcard"""
    private const val CARD = """/storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}|/mnt/media_rw/[^/\s]+"""

    private val rules = listOf(
        // Headers hold their secret to the end of the line.
        Rule("""(?i)\b(set-cookie|cookie|proxy-authorization|authorization)(["']?\s*[:=]\s*)[^\n]+""") { "${it.groupValues[1]}: [removed]" },
        // Addresses keep the server and page. What follows them can hold sign-in codes.
        Rule("""(?i)\b(https?|wss?|ftp)://[^\s"'<>]+""") { address(it.value) },
        Rule("""(?i)(?<![\w-])([\w-]{0,40}(?:token|password|passwd|secret|api_?key|session_?id|auth_?code|authorizationcode|credential|signature)[\w-]{0,40})(["']?\s*[:=]\s*)(\[removed\]|"[^"\n]*"|'[^'\n]*'|[^\s,;&)\}\]]+)""") {
            "${it.groupValues[1]}${it.groupValues[2]}[removed]"
        },
        Rule("""(?i)\b(bearer|basic)\s+[\w.~+/=-]{8,}""") { "${it.groupValues[1]} [removed]" },
        Rule("""(?<![\w-])eyJ[\w-]{8,}\.[\w.-]+""") { "[token]" },
        Rule("""(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]++@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+""") { "[email]" },
        Rule("""(?<!\d)7656119\d{10}(?!\d)|\[?\bU:1:\d+\]?|\bSTEAM_\d:\d:\d+""") { "[Steam id]" },
        // Files. PortHub's own folders say what went wrong; the rest are the player's own names.
        Rule("""content://([^/\s"']+)$END""") { "content://${it.groupValues[1]}/[file]" },
        Rule("""/data/app/(?:~~[^/\s]+/)?([\w.]+)-[^/\s]+""") { "[app ${it.groupValues[1]}]" },
        Rule("""/data/(?:user(?:_de)?/\d+|data)/([\w.]+)/files/imported/$END""") { "[data of ${it.groupValues[1]}]/files/imported/[file]" },
        Rule("""/data/(?:user(?:_de)?/\d+|data)/([\w.]+)""") { "[data of ${it.groupValues[1]}]" },
        Rule("""(?:$STORAGE)(?=/PortHub\b|/Android/(?:data|obb|media)/)""") { "[storage]" },
        Rule("""(?:$CARD)(?=/PortHub\b|/Android/(?:data|obb|media)/)""") { "[card]" },
        Rule("""(?:$STORAGE)/$END""") { "[storage]/[file]" },
        Rule("""(?:$CARD)(?:/$END)?""") { "[card]/[file]" },
        Rule("""(?i)\b([a-z]:[\\/]+users[\\/]+)[^\\/\n"'<>|:]+""") { "${it.groupValues[1]}[user]" },
        Rule("""(?<![\w.])/(home|Users)/[^/\s"'<>|:]+""") { "/${it.groupValues[1]}/[user]" },
        // Network addresses. A version of four numbers can look the same, unless it's written v1.2.3.4.
        Rule("""(?<![\w.])(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)(?![\w]|\.\d)""") { if (it.value == "127.0.0.1") it.value else "[address]" },
        Rule("""(?<![\w:.])[0-9A-Fa-f:]{6,}(?![\w:])""") { if (isAddress(it.value)) "[address]" else it.value },
        // Nothing PortHub writes itself is this long without a space.
        Rule("""(?<![\w+/=-])[\w+/=-]{100,}""") { "[long text]" },
    )

    fun clean(text: String): String = try {
        var out = text
        for (r in rules) out = r.regex.replace(out, r.replace)
        for (n in names) out = Regex("(?<!\\w)" + Regex.escape(n) + "(?!\\w)", RegexOption.IGNORE_CASE).replace(out) { "[account]" }
        out
    } catch (t: Throwable) {
        "[left out: PortHub couldn't check this text for private details]"
    }

    private fun address(url: String): String {
        val scheme = url.substringBefore("://")
        val rest = url.substringAfter("://")
        val end = rest.indexOfFirst { it == '?' || it == '#' }
        val page = if (end < 0) rest else rest.substring(0, end)
        val host = page.substringBefore('/').substringAfterLast('@')
        val path = if ('/' in page) "/" + page.substringAfter('/') else ""
        return "$scheme://$host$path" + if (end < 0) "" else "?[removed]"
    }

    /** IPv6 or a hardware address; not a time ("10:26:33") or C++'s "::". */
    private fun isAddress(s: String): Boolean {
        val groups = s.split(':')
        return groups.all { it.length <= 4 } && s.any(Char::isDigit) &&
            (groups.size >= 6 || "::" in s && groups.count(String::isNotEmpty) >= 2)
    }
}
