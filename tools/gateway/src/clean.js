// Takes private details out of text once more, with the same rules as PortHub's ReportCleaner.kt. Both are tested with
// app/src/test/java/dev/porthub/diagnostics/cleaner-cases.json: change them together.

const END = String.raw`[^\n\t"'<>|]*?(?=: |[\n\t"'<>|]|$)`
const STORAGE = String.raw`/storage/emulated/\d+|/data/media/\d+|/sdcard`
const CARD = String.raw`/storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}|/mnt/media_rw/[^/\s]+`
const OURS = String.raw`(?=/PortHub\b|/Android/(?:data|obb|media)/)`

const rule = (pattern, replace, flags = 'g') => [new RegExp(pattern, flags), replace]

const RULES = [
  rule(String.raw`\b(set-cookie|cookie|proxy-authorization|authorization)(["']?\s*[:=]\s*)[^\n]+`, '$1: [removed]', 'gi'),
  rule(String.raw`\b(?:https?|wss?|ftp)://[^\s"'<>]+`, address, 'gi'),
  rule(String.raw`(?<![\w-])([\w-]{0,40}(?:token|password|passwd|secret|api_?key|session_?id|auth_?code|authorizationcode|credential|signature)[\w-]{0,40})(["']?\s*[:=]\s*)(\[removed\]|"[^"\n]*"|'[^'\n]*'|[^\s,;&)}\]]+)`, '$1$2[removed]', 'gi'),
  rule(String.raw`\b(bearer|basic)\s+[\w.~+/=-]{8,}`, '$1 [removed]', 'gi'),
  rule(String.raw`(?<![\w-])eyJ[\w-]{8,}\.[\w.-]+`, '[token]'),
  rule(String.raw`(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+`, '[email]'),
  rule(String.raw`(?<!\d)7656119\d{10}(?!\d)|\[?\bU:1:\d+\]?|\bSTEAM_\d:\d:\d+`, '[Steam id]'),
  rule(String.raw`content://([^/\s"']+)${END}`, 'content://$1/[file]'),
  rule(String.raw`/data/app/(?:~~[^/\s]+/)?([\w.]+)-[^/\s]+`, '[app $1]'),
  rule(String.raw`/data/(?:user(?:_de)?/\d+|data)/([\w.]+)/files/imported/${END}`, '[data of $1]/files/imported/[file]'),
  rule(String.raw`/data/(?:user(?:_de)?/\d+|data)/([\w.]+)`, '[data of $1]'),
  rule(`(?:${STORAGE})${OURS}`, '[storage]'),
  rule(`(?:${CARD})${OURS}`, '[card]'),
  rule(`(?:${STORAGE})/${END}`, '[storage]/[file]'),
  rule(`(?:${CARD})(?:/${END})?`, '[card]/[file]'),
  rule(String.raw`\b([a-z]:[\\/]+users[\\/]+)[^\\/\n"'<>|:]+`, '$1[user]', 'gi'),
  rule(String.raw`(?<![\w.])/(home|Users)/[^/\s"'<>|:]+`, '/$1/[user]'),
  rule(String.raw`(?<![\w.])(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)(?![\w]|\.\d)`, (a) => (a === '127.0.0.1' ? a : '[address]')),
  rule(String.raw`(?<![\w:.])[0-9A-Fa-f:]{6,}(?![\w:])`, (a) => (isAddress(a) ? '[address]' : a)),
  rule(String.raw`(?<![\w+/=-])[\w+/=-]{100,}`, '[long text]'),
]

function address(url) {
  const [scheme, rest] = [url.slice(0, url.indexOf('://')), url.slice(url.indexOf('://') + 3)]
  const end = rest.search(/[?#]/)
  const page = end < 0 ? rest : rest.slice(0, end)
  const slash = page.indexOf('/')
  const server = slash < 0 ? page : page.slice(0, slash)
  return `${scheme}://${server.slice(server.lastIndexOf('@') + 1)}${slash < 0 ? '' : page.slice(slash)}${end < 0 ? '' : '?[removed]'}`
}

/** IPv6 or a hardware address; not a time or C++'s "::". */
function isAddress(s) {
  const groups = s.split(':')
  return groups.every((g) => g.length <= 4) && /\d/.test(s) && (groups.length >= 6 || (s.includes('::') && groups.filter(Boolean).length >= 2))
}

export const clean = (text) => RULES.reduce((out, [regex, replace]) => out.replace(regex, replace), text)
