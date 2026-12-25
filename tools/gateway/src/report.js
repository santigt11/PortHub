// What a report may contain, which reports are about the same problem, and how an issue looks.
import { clean } from './clean.js'

export const MAX_BYTES = 16 * 1024
/** Goes up when what players are told about sending changes. Older consents are refused then. */
export const CONSENT = 1

const line = (max) => ({ max, line: true })
const oneOf = (...values) => ({ values })
const COMMON = {
  v: oneOf(1), consent: oneOf(CONSENT), kind: oneOf('play', 'problem'),
  id: { pattern: /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/ }, port: { pattern: /^[a-z0-9][a-z0-9._-]{0,79}$/ },
  release: line(100), app: line(30), model: line(100), android: line(20),
  chip: { ...line(60), optional: true }, gpu: { ...line(100), optional: true }, driver: { ...line(100), optional: true }, engine: { ...line(60), optional: true },
  words: { max: 4000, optional: true },
}
const PLAY = {
  result: oneOf('GREAT', 'PROBLEMS', 'STUCK', 'FAILS'), smooth: { ...oneOf('SMOOTH', 'UNEVEN', 'SLOW'), optional: true },
  problems: { list: ['CRASHES', 'GRAPHICS', 'SOUND', 'CONTROLS', 'SAVES', 'LOADING', 'ONLINE', 'TEXT'], optional: true },
}
const PROBLEM = {
  type: oneOf('setup', 'crash', 'graphics', 'sound', 'controls', 'saves', 'other'), abi: oneOf('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86'),
  step: { ...line(60), optional: true }, error: { ...line(500), optional: true }, stack: { max: 6000, optional: true },
}

export class Refused extends Error {}

/** Characters that hide text or turn its direction, and control characters other than a new line or a tab. */
const HIDDEN = /[\u0000-\u0008\u000b-\u001f\u007f-\u009f\u200b-\u200f\u2028-\u202e\u2060-\u2069\ufeff]/g

/** The report with only the fields it may have, cleaned. Throws [Refused], whose message never repeats what was sent. */
export function read(input) {
  if (input === null || typeof input !== 'object' || Array.isArray(input)) throw new Refused('not a report')
  const fields = { ...COMMON, ...(input.kind === 'play' ? PLAY : PROBLEM) }
  if (Object.keys(input).some((k) => !Object.hasOwn(fields, k))) throw new Refused('a field that is not known')
  const out = {}
  for (const [name, rule] of Object.entries(fields)) {
    const value = input[name]
    if (value === undefined || value === null || value === '') {
      if (rule.optional) continue
      throw new Refused(`${name} is missing`)
    }
    const wrong = new Refused(`${name} is not right`)
    if (rule.values) {
      if (!rule.values.includes(value)) throw wrong
      out[name] = value
    } else if (rule.list) {
      if (!Array.isArray(value) || value.length > rule.list.length || new Set(value).size !== value.length || value.some((v) => !rule.list.includes(v))) throw wrong
      if (value.length) out[name] = value
    } else {
      if (typeof value !== 'string' || (rule.pattern ? !rule.pattern.test(value) : value.length > rule.max)) throw wrong
      if (rule.line && /[\r\n]/.test(value)) throw wrong
      const text = rule.pattern ? value : clean(value.replace(/\r\n?/g, '\n').replace(HIDDEN, '')).trim().slice(0, rule.max)
      if (text) out[name] = text
      else if (!rule.optional) throw wrong
    }
  }
  return out
}

/** An error without what differs from one device or run to the next. */
const plain = (s) => (s ?? '').replace(/\[[^\]\n]*\]/g, '[]').replace(/(["'])[^"'\n]*\1/g, '""').replace(/0x[0-9a-f]+/gi, '#').replace(/\d+/g, '#').replace(/\s+/g, ' ').trim().toLowerCase()

/** The first places in the code a crash names, without line numbers or addresses. */
export function frames(stack) {
  return (stack ?? '').split('\n').map((l) => {
    const java = /^\s*at\s+([\w.$<>/]+)\(/.exec(l)
    if (java) return java[1]
    const native = /^\s*#\d+\s+pc\s+[0-9a-f]+\s+(.+?)(?:\s+\(offset [^)]*\))?(?:\s+\(([^)+]+).*)?$/i.exec(l)
    return native ? `${native[1].split('/').pop()} ${native[2] ?? ''}`.trim() : null
  }).filter(Boolean).slice(0, 5)
}

export async function problemId(r) {
  const same = JSON.stringify([r.type, r.port, plain(r.engine), r.abi, r.step ?? '', plain(r.error), frames(r.stack)])
  return hex(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(same))).slice(0, 32)
}

export const hex = (buffer) => [...new Uint8Array(buffer)].map((b) => b.toString(16).padStart(2, '0')).join('')

/** "@" in a title would name somebody; the rest means nothing there. */
const titleText = (s) => s.replace(/@/g, '(at)').replace(/[`<>]/g, '').replace(/#(?=\d)/g, 'no. ').replace(/\s+/g, ' ').trim()
export const title = (r) => titleText(`[${r.type[0].toUpperCase()}${r.type.slice(1)}] ${r.port}: ${r.error ?? r.step ?? 'no error given'}`).slice(0, 140)

/** Shows [text] as it is: no link, picture, mention or hidden comment works inside, and it can't end the block early. */
export function block(text) {
  const longest = Math.max(2, ...[...text.matchAll(/`+/g)].map((m) => m[0].length))
  const fence = '`'.repeat(longest + 1)
  return `${fence}text\n${text.replace(/<!--/g, '< !--')}\n${fence}`
}

const START = '<!-- porthub:start -->'
const FINISH = '<!-- porthub:end -->'
export const mark = (id) => `<!-- porthub-problem:${id} -->`
const day = (ms) => new Date(ms).toISOString().slice(0, 10)

/** [versions]: rows of problem_versions. [words]: what the last players wrote. */
export function issueBody(problem, versions, words) {
  const about = JSON.parse(problem.about)
  const facts = [
    `Port: ${problem.port}`, about.engine && `Engine: ${about.engine}`, `CPU type: ${about.abi}`, about.step && `Step: ${about.step}`, about.error && `Error: ${about.error}`,
    `Reports: ${problem.count}`, `First: ${day(problem.first)}`, `Last: ${day(problem.last)}`,
  ].filter(Boolean).join('\n')
  const seen = versions.map((v) => `${v.count} x ${v.release}, PortHub ${v.app}, Android ${v.android}`).join('\n')
  return [
    mark(problem.id), START, 'Players sent this from PortHub. The part up to the end mark is rewritten when more arrive; write below it.', block(facts),
    about.stack && `First lines of the crash:\n\n${block(about.stack.split('\n').slice(0, 25).join('\n'))}`, `Versions:\n\n${block(seen)}`,
    words.length ? `What the last players wrote:\n\n${words.map(block).join('\n\n')}` : null, FINISH,
  ].filter(Boolean).join('\n\n')
}

/** [body] with our part replaced. Null when a maintainer took the marks out: then the text is theirs. */
export function updated(body, fresh) {
  const from = body.indexOf(START); const to = body.indexOf(FINISH)
  if (from < 0 || to < from) return null
  return body.slice(0, from) + fresh.slice(fresh.indexOf(START), fresh.indexOf(FINISH)) + body.slice(to)
}
