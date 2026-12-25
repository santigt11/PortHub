// PortHub's report gateway: takes reports players chose to send. See docs/report-gateway.md for what it does and why.
import { GitHub, GitHubSaysNo } from './github.js'
import { CONSENT, MAX_BYTES, Refused, hex, issueBody, mark, problemId, read, title, updated } from './report.js'

/** [failures]: how many runs in a row GitHub may fail before the maintainers hear of it; six are an hour. */
export const LIMITS = { senderHour: 10, day: 500, issuesDay: 10, perRun: 5, failures: 6 }
const HOUR = 3_600_000
const DAY = 24 * HOUR
const KEEP = 30 * DAY

const dayOf = (ms) => new Date(ms).toISOString().slice(0, 10)
const log = (event, more = {}) => console.log(JSON.stringify({ event, ...more }))
const say = (status, body, headers = {}) => Response.json(body, { status, headers: { 'cache-control': 'no-store', 'x-content-type-options': 'nosniff', ...headers } })

export default {
  async fetch(request, env) {
    try {
      return await answer(request, env)
    } catch (e) {
      // The message could repeat something from a report, so only the kind of error is logged.
      log('failed', { error: e?.name })
      return say(503, { status: 'later' }, { 'retry-after': '3600' })
    }
  },
  async scheduled(controller, env) { await run(env, controller.scheduledTime) },
}

async function answer(request, env) {
  const path = new URL(request.url).pathname
  const one = /^\/v1\/reports\/([0-9a-f-]{36})$/.exec(path)
  if (path === '/v1/status' && request.method === 'GET') {
    // Said here too: when every run is cut off, the warning can't reach GitHub either.
    const stuck = parseInt(await setting(env, 'trouble'), 10) >= LIMITS.failures
    return say(200, { open: (await setting(env, 'open')) === 'yes', consent: CONSENT, ...(stuck && { stuck }) })
  }
  if (path === '/v1/reports' && request.method === 'POST') return take(request, env, Date.now())
  // Also works while the service is switched off.
  if (one && request.method === 'DELETE') return remove(one[1], env)
  return say(404, { status: 'refused', reason: 'nothing here' })
}

const setting = async (env, name) => (await env.DB.prepare('SELECT value FROM settings WHERE name = ?').bind(name).first())?.value
const set = (env, name, value) => env.DB.prepare('INSERT INTO settings (name, value) VALUES (?1, ?2) ON CONFLICT DO UPDATE SET value = ?2').bind(name, String(value))
const count = (env, now, what) => env.DB.prepare(`INSERT INTO days (day, ${what}) VALUES (?, 1) ON CONFLICT DO UPDATE SET ${what} = ${what} + 1`).bind(dayOf(now))

/** The body as text, or null when it's larger than a report can be. Never holds more than that. */
async function body(request) {
  if (Number(request.headers.get('content-length')) > MAX_BYTES) return null
  const parts = []; let size = 0
  for await (const part of request.body ?? []) {
    size += part.byteLength
    if (size > MAX_BYTES) return null
    parts.push(part)
  }
  return new TextDecoder().decode(await new Blob(parts).arrayBuffer())
}

/** The sender's address, scrambled with a key that's different every day. For IPv6, one connection's many addresses count as one. */
export async function scramble(address, secret, now) {
  let who = address ?? 'unknown'
  if (who.includes(':')) {
    const [head, tail] = who.split('::').map((h) => h.split(':').filter(Boolean))
    who = (tail ? [...head, ...Array(Math.max(0, 8 - head.length - tail.length)).fill('0'), ...tail] : head).slice(0, 4).map((g) => g.padStart(4, '0').toLowerCase()).join(':')
  }
  const key = await crypto.subtle.importKey('raw', new TextEncoder().encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign'])
  return hex(await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(`${dayOf(now)} ${who}`))).slice(0, 24)
}

async function take(request, env, now) {
  if ((await setting(env, 'open')) !== 'yes') return say(503, { status: 'off' }, { 'retry-after': '86400' })
  if (!env.SENDER_KEY) throw new Error('SENDER_KEY is missing')
  const hour = Math.floor(now / HOUR)
  const sender = await scramble(request.headers.get('cf-connecting-ip'), env.SENDER_KEY, now)
  const full = async () => {
    const { sent, today } = await env.DB.prepare('SELECT (SELECT count FROM senders WHERE sender = ?1 AND hour = ?2) AS sent, (SELECT accepted FROM days WHERE day = ?3) AS today')
      .bind(sender, hour, dayOf(now)).first()
    if (sent >= LIMITS.senderHour) return say(429, { status: 'later' }, { 'retry-after': '3600' })
    if (today >= LIMITS.day) return say(429, { status: 'later' }, { 'retry-after': '43200' })
  }
  // Nothing is written for these two, so that a flood can't use up the database's daily limit.
  const early = await full()
  if (early) return early

  const seen = env.DB.prepare('INSERT INTO senders (sender, hour, count) VALUES (?, ?, 1) ON CONFLICT DO UPDATE SET count = count + 1').bind(sender, hour)
  const refuse = async (status, reason) => {
    await env.DB.batch([seen, count(env, now, 'refused')])
    log('refused', { reason })
    return say(status, { status: 'refused', reason })
  }
  const text = await body(request)
  if (text === null) return refuse(413, 'too large')
  let report
  try { report = read(JSON.parse(text)) } catch (e) {
    if (e instanceof Refused) return refuse(400, e.message)
    if (e instanceof SyntaxError) return refuse(400, 'not a report')
    throw e
  }

  const { id, kind, port, model } = report
  const duplicate = () => say(200, { status: 'duplicate' })
  const known = env.DB.prepare('SELECT 1 FROM reports WHERE id = ?').bind(id)
  if (await known.first()) return duplicate()
  const { v, consent, id: _, ...kept } = report
  const problem = kind === 'problem' ? await problemId(report) : null
  const steps = [
    // Fails when the id is there already, and then none of the rest counts either. So it does when others took the last places since the
    // look above: the kind is null then, which the table refuses. The whole batch is one transaction, so nobody gets in between.
    env.DB.prepare(`INSERT INTO reports (id, kind, port, model, made, state, body, sender, problem) VALUES (?1,
      CASE WHEN COALESCE((SELECT count FROM senders WHERE sender = ?7 AND hour = ?9), 0) < ?10 AND COALESCE((SELECT accepted FROM days WHERE day = ?11), 0) < ?12 THEN ?2 END,
      ?3, ?4, ?5, 'waiting', ?6, ?7, ?8)`).bind(id, kind, port, model, now, JSON.stringify(kept), sender, problem, hour, LIMITS.senderHour, dayOf(now), LIMITS.day),
    seen, count(env, now, 'accepted'),
  ]
  if (problem) {
    const about = JSON.stringify({ type: report.type, engine: report.engine, abi: report.abi, step: report.step, error: report.error, stack: report.stack })
    steps.push(
      env.DB.prepare('INSERT INTO problems (id, port, title, about, count, first, last) VALUES (?1, ?2, ?3, ?4, 1, ?5, ?5) ON CONFLICT DO UPDATE SET count = count + 1, last = ?5')
        .bind(problem, port, title(report), about, now),
      env.DB.prepare('INSERT INTO problem_versions (problem, release, app, android, count, first) VALUES (?, ?, ?, ?, 1, ?) ON CONFLICT DO UPDATE SET count = count + 1')
        .bind(problem, report.release, report.app, report.android, now),
    )
  } else {
    // Somebody who changes their mind the same day counts once.
    steps.push(env.DB.prepare("UPDATE reports SET state = 'replaced', body = NULL WHERE sender = ? AND kind = 'play' AND port = ? AND model = ? AND state = 'waiting' AND id <> ?").bind(sender, port, model, id))
  }
  try { await env.DB.batch(steps) } catch (e) {
    // Two copies at the same moment: the other one was first.
    if (await known.first()) return duplicate()
    const late = await full()
    if (late) return late
    throw e
  }
  log('accepted', { kind })
  return say(200, { status: 'accepted' })
}

/** The random id is known only to the device that made the report. The id stays until the report would have gone, so a copy doesn't come back. */
async function remove(id, env) {
  const { problem } = (await env.DB.prepare('SELECT problem FROM reports WHERE id = ?').bind(id).first()) ?? {}
  const [{ meta }] = await env.DB.batch([
    env.DB.prepare("UPDATE reports SET state = 'deleted', body = NULL, sender = NULL WHERE id = ? AND state <> 'deleted'").bind(id),
    ...(problem ? [rewrite(env, 'id = ?').bind(problem), ...forget(env, 'id = ?', problem)] : []),
  ])
  return meta.changes ? say(200, { status: 'deleted' }) : say(404, { status: 'refused', reason: 'no such report' })
}

/** Has the issues of the problems [which] written again, without the words of reports that are gone. */
const rewrite = (env, which) => env.DB.prepare(`UPDATE problems SET written_count = -1, written_at = 0 WHERE issue IS NOT NULL AND ${which}`)

/** Problems no issue was made of keep the first report's error. They go with their last report. */
const forget = (env, which, ...values) => [
  env.DB.prepare(`DELETE FROM problems WHERE issue IS NULL AND trying IS NULL AND ${which} AND NOT EXISTS (SELECT 1 FROM reports WHERE problem = problems.id AND state = 'waiting')`).bind(...values),
  env.DB.prepare('DELETE FROM problem_versions WHERE NOT EXISTS (SELECT 1 FROM problems WHERE id = problem_versions.problem)'),
]

/** Every ten minutes: deletes what's old, then writes issues. Deleting also happens while the service is switched off. */
export async function run(env, now) {
  await env.DB.batch([
    rewrite(env, 'id IN (SELECT problem FROM reports WHERE made < ? AND body IS NOT NULL)').bind(now - KEEP),
    env.DB.prepare('DELETE FROM reports WHERE made < ?').bind(now - KEEP),
    ...forget(env, 'last < ?', now - KEEP),
    env.DB.prepare('UPDATE reports SET sender = NULL WHERE sender IS NOT NULL AND made < ?').bind(now - DAY),
    env.DB.prepare('DELETE FROM senders WHERE hour < ?').bind(Math.floor((now - DAY) / HOUR)),
    env.DB.prepare('DELETE FROM days WHERE day < ?').bind(dayOf(now - 60 * DAY)),
  ])
  if ((await setting(env, 'open')) !== 'yes' || !env.GITHUB_REPO || Number(await setting(env, 'pause')) > now) return
  // Only one run writes at a time. A run lasts 15 minutes at most, so a lease left behind by one that died ends after that.
  const before = await setting(env, 'lease')
  const lease = await env.DB.prepare("UPDATE settings SET value = ?1 WHERE name = 'lease' AND CAST(value AS INTEGER) < ?2").bind(String(now + 16 * 60_000), now).run()
  if (!lease.meta.changes) return
  // A run always gives its lease back, so the last one was ended halfway, for example for using too much processor time. The run after it had to wait: two are lost.
  if (before !== '0') {
    log('cut off')
    await (await trouble(env, now, 2, 'the last one was cut off')).run()
  }
  try {
    const github = new GitHub(env)
    await write(env, github, now)
    await warn(env, github, now)
  } catch (e) {
    log('github', { error: e?.name, status: e?.status })
    await env.DB.batch([await trouble(env, now, 1, e?.status ? `GitHub answered ${e.status}` : 'GitHub did not answer'), ...(e?.pause ? [set(env, 'pause', e.pause)] : [])])
  } finally {
    await set(env, 'lease', 0).run()
  }
}

/** Notes that [more] runs failed, on top of those just before them. */
async function trouble(env, now, more, why) {
  const failures = Number((await setting(env, 'trouble')).split(' ')[0]) + more
  return set(env, 'trouble', `${failures} runs in a row failed until ${dayOf(now)}: ${why}`)
}

async function write(env, github, now) {
  const { issues } = (await env.DB.prepare('SELECT issues FROM days WHERE day = ?').bind(dayOf(now)).first()) ?? { issues: 0 }
  const { results } = await env.DB.prepare(`
    SELECT * FROM problems WHERE (issue IS NULL AND state = 'open' AND ?1 > 0) OR (issue IS NOT NULL AND state <> 'gone' AND count > written_count AND written_at < ?2)
    ORDER BY issue IS NOT NULL, count DESC, first LIMIT ?3`).bind(LIMITS.issuesDay - issues, now - DAY, LIMITS.perRun).all()
  let left = LIMITS.issuesDay - issues
  for (const p of results) {
    if (p.issue === null && left <= 0) continue
    if (!github.token) await github.signIn()
    const versions = (await env.DB.prepare('SELECT * FROM problem_versions WHERE problem = ? ORDER BY first DESC LIMIT 20').bind(p.id).all()).results
    const last = (await env.DB.prepare("SELECT body FROM reports WHERE problem = ? AND state = 'waiting' ORDER BY made DESC LIMIT 3").bind(p.id).all()).results
    const text = issueBody(p, versions, last.map((r) => JSON.parse(r.body).words).filter(Boolean))
    if (p.issue === null) { await create(env, github, p, text, now); left-- } else await update(env, github, p, versions, text, now)
  }
}

const written = (env, p, now) => env.DB.prepare('UPDATE problems SET written_count = ?, written_at = ? WHERE id = ?').bind(p.count, now, p.id)

async function create(env, github, p, text, now) {
  const done = (number) => env.DB.batch([
    env.DB.prepare('UPDATE problems SET issue = ?, trying = NULL WHERE id = ?').bind(number, p.id), written(env, p, now), count(env, now, 'issues'),
  ])
  // An earlier try got no answer: the issue may be there.
  if (p.trying !== null) {
    const number = await github.find(mark(p.id), p.trying - HOUR)
    if (number !== null) return done(number)
  }
  await env.DB.prepare('UPDATE problems SET trying = ? WHERE id = ?').bind(now, p.id).run()
  let issue
  try { issue = await github.create(p.title, text, ['from players', JSON.parse(p.about).type]) } catch (e) {
    // GitHub refused, so there's nothing to look for next time.
    if (e instanceof GitHubSaysNo) await env.DB.prepare('UPDATE problems SET trying = NULL WHERE id = ?').bind(p.id).run()
    throw e
  }
  await done(issue.number)
}

/** Brings an issue's numbers up to date. What a maintainer wrote, closed or renamed stays as it is. */
async function update(env, github, p, versions, text, now) {
  let issue
  try { issue = await github.get(p.issue) } catch (e) {
    if (!(e instanceof GitHubSaysNo) || ![301, 404, 410].includes(e.status)) throw e
    return env.DB.prepare("UPDATE problems SET state = 'gone' WHERE id = ?").bind(p.id).run()
  }
  if (issue.state === 'closed') {
    const closed = Date.parse(issue.closed_at)
    // A version nobody had reported before the issue was closed.
    const without = p.written_count < 0 ? updated(issue.body ?? '', text) : null
    if (without !== null && without !== issue.body) await github.write(p.issue, without)
    const back = p.closed_at === closed && p.came_back ? false : versions.some((v) => v.first > closed)
    if (back) await github.label(p.issue, 'came back')
    return env.DB.batch([env.DB.prepare("UPDATE problems SET state = 'closed', closed_at = ?, came_back = ? WHERE id = ?").bind(closed, back || (p.closed_at === closed && p.came_back) ? 1 : 0, p.id), written(env, p, now)])
  }
  const next = updated(issue.body ?? '', text)
  if (next !== null && next !== issue.body) await github.write(p.issue, next)
  await env.DB.batch([env.DB.prepare("UPDATE problems SET state = 'open' WHERE id = ?").bind(p.id), written(env, p, now)])
}

/** Tells the maintainers when the service needs a look, at most once a week. */
async function warn(env, github, now) {
  const [failures, alerted] = [await setting(env, 'trouble'), Number(await setting(env, 'alerted'))]
  const failed = parseInt(failures, 10) >= LIMITS.failures
  if (failures && !failed) await set(env, 'trouble', '').run()
  if (alerted > now - 7 * DAY) return
  const { accepted = 0, refused = 0 } = (await env.DB.prepare('SELECT accepted, refused FROM days WHERE day = ?').bind(dayOf(now)).first()) ?? {}
  const { waiting } = await env.DB.prepare("SELECT COUNT(*) AS waiting FROM problems WHERE issue IS NULL AND state = 'open'").first()
  const why = [
    failed && failures, accepted >= LIMITS.day * 0.8 && `${accepted} reports today, of ${LIMITS.day} at most`, refused > 100 && `${refused} refused today`,
    waiting > 20 && `${waiting} problems wait for an issue`,
  ].filter(Boolean)
  if (!why.length) return
  if (!github.token) await github.signIn()
  // Noted first: a missed warning is better than one every ten minutes.
  await env.DB.batch([set(env, 'alerted', now), set(env, 'trouble', '')])
  await github.create('The report gateway needs a look', why.join('\n\n'), ['gateway'])
}
