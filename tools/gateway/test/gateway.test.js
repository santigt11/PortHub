import assert from 'node:assert/strict'
import { after, before, beforeEach, test } from 'node:test'
import { KEYS, REPO, gateway, ip, play, pretendGitHub, problem } from './helpers.js'

const HOUR = 3_600_000; const DAY = 24 * HOUR
let hub, g
before(async () => { hub = await pretendGitHub(); g = await gateway(hub) })
after(async () => { await g?.stop(); await hub?.stop() })
beforeEach(async () => {
  for (const t of ['reports', 'problems', 'problem_versions', 'senders', 'days']) await g.db.prepare(`DELETE FROM ${t}`).run()
  await g.db.prepare("UPDATE settings SET value = CASE name WHEN 'open' THEN 'yes' WHEN 'trouble' THEN '' ELSE '0' END").run()
  Object.assign(hub, { issues: [], calls: [], tokens: 0, next: null, badKey: false }); g.logs.length = 0
})
const made = () => hub.calls.filter((c) => c.method === 'POST' && c.path === `/repos/${REPO}/issues`).length

test('takes a report once, also when it arrives again', async () => {
  const p = problem()
  assert.deepEqual(await g.post(p), { code: 200, retry: null, status: 'accepted' })
  assert.equal((await g.post(p)).status, 'duplicate')
  assert.equal((await g.one('SELECT count FROM problems')).count, 1)
  assert.deepEqual(await g.one('SELECT accepted, refused FROM days'), { accepted: 1, refused: 0 })
})

test('twenty copies at the same moment count once', async () => {
  const p = problem()
  const answers = await Promise.all(Array.from({ length: 20 }, () => g.post(p, { ip: ip() })))
  assert.equal(answers.filter((a) => a.status === 'accepted').length, 1)
  assert.equal(answers.filter((a) => a.status === 'duplicate').length, 19)
  assert.equal((await g.one('SELECT count FROM problems')).count, 1)
})

test('many players with the same problem make one issue, another problem makes another', async () => {
  await Promise.all(Array.from({ length: 15 }, (_, i) => g.post(problem({ release: `v${i % 3}`, words: `player ${i}` }), { ip: ip() })))
  await g.post(problem({ error: 'java.lang.OutOfMemoryError' }), { ip: ip() })
  await g.tick(); await g.tick(Date.now() + 1000)
  assert.equal(hub.issues.length, 2)
  assert.match(hub.issues[0].body, /Reports: 15/)
  assert.equal(hub.issues[0].body.match(/5 x v\d/g).length, 3)
  assert.equal(hub.issues[0].body.match(/player \d+/g).length, 3)
  assert.deepEqual(hub.issues[0].labels, ['from players', 'crash'])
})

test('asks GitHub only for issues in one repository', async () => {
  await g.post(problem()); await g.tick()
  assert.deepEqual(hub.calls[0].body, { repositories: ['reports'], permissions: { issues: 'write' } })
})

test('"how it runs" never makes an issue, and a changed mind counts once', async () => {
  const first = play(); const second = play({ result: 'GREAT', problems: undefined })
  await g.post(first); await g.post(second); await g.post(play(), { ip: ip() }); await g.post(play({ model: 'Other' }))
  await g.tick()
  assert.equal(hub.calls.length, 0)
  assert.equal((await g.one('SELECT state, body FROM reports WHERE id = ?', first.id)).state, 'replaced')
  assert.equal((await g.one("SELECT COUNT(*) AS n FROM reports WHERE state = 'waiting'")).n, 3)
})

test('refuses what is too large, broken or agreed to under other words', async () => {
  assert.equal((await g.post(null, { raw: 'x'.repeat(17_000) })).code, 413)
  assert.equal((await g.post(null, { raw: '{' })).code, 400)
  assert.equal((await g.post(play({ consent: 2 }))).reason, 'consent is not right')
  const stream = new ReadableStream({ start(c) { for (let i = 0; i < 5; i++) c.enqueue(new Uint8Array(8192).fill(97)); c.close() } })
  const long = await g.mf.dispatchFetch('http://gateway/v1/reports', { method: 'POST', body: stream, duplex: 'half', headers: { 'cf-connecting-ip': ip() } })
  assert.equal(long.status, 413); await long.text()
  assert.equal((await g.one('SELECT refused FROM days')).refused, 4)
  assert.equal((await g.one('SELECT COUNT(*) AS n FROM reports')).n, 0)
  for (const [method, path] of [['GET', '/v1/reports'], ['PUT', '/v1/reports'], ['GET', '/'], ['DELETE', '/v1/reports/x']]) {
    const r = await g.mf.dispatchFetch(`http://gateway${path}`, { method }); assert.equal(r.status, 404); await r.text()
  }
})

test('a flood from one sender stops after ten, and others can still send', async () => {
  const v6 = (n) => ({ ip: `2001:db8:1:2:${n}::1` })
  const answers = []
  for (let i = 0; i < 14; i++) answers.push(await g.post(play({ port: `game-${i}` }), v6(i)))
  assert.deepEqual(answers.map((a) => a.code), [...Array(10).fill(200), ...Array(4).fill(429)])
  assert.equal(answers[13].retry, '3600')
  assert.equal((await g.post(play(), { ip: '2001:db8:1:3::1' })).code, 200)
  assert.equal((await g.one('SELECT MAX(count) AS n FROM senders')).n, 10)
})

test('the limits also hold for reports that arrive at the same moment', async () => {
  const same = { ip: '203.0.113.60' }
  const codes = (await Promise.all(Array.from({ length: 30 }, (_, i) => g.post(problem({ error: `kind ${i}`, port: `game-${i}` }), same)))).map((a) => a.code)
  assert.equal(codes.filter((c) => c === 200).length, 10); assert.equal(codes.filter((c) => c === 429).length, 20)
  assert.equal((await g.one('SELECT MAX(count) AS n FROM senders')).n, 10); assert.equal((await g.one('SELECT COUNT(*) AS n FROM problems')).n, 10)
  await g.db.prepare('UPDATE days SET accepted = 495').run()
  const day = (await Promise.all(Array.from({ length: 20 }, () => g.post(play(), { ip: ip() })))).map((a) => a.code)
  assert.equal(day.filter((c) => c === 200).length, 5); assert.equal((await g.one('SELECT accepted FROM days')).accepted, 500)
})

test('a deleted problem report leaves nothing to make an issue of', async () => {
  const p = problem({ error: 'remember this error', words: 'and this' }); await g.post(p)
  assert.equal((await g.remove(p.id)).status, 'deleted'); await g.tick()
  assert.equal(hub.issues.length, 0); assert.ok(!(await g.stored()).includes('remember')); assert.equal((await g.all('SELECT * FROM problem_versions')).length, 0)
  // Somebody else has the same problem: it stays.
  const [a, b] = [problem(), problem()]; await g.post(a); await g.post(b, { ip: ip() }); await g.remove(a.id); await g.tick()
  assert.equal(hub.issues.length, 1)
})

test("a player's words leave the issue when the report is deleted or too old, also a closed one", async () => {
  const now = Date.now()
  const [a, b] = [problem({ words: 'first words' }), problem({ words: 'second words' })]
  await g.post(a); await g.post(b, { ip: ip() }); await g.tick(now)
  hub.issues[0].body += '\nmy own note'
  assert.match(hub.issues[0].body, /first words/)
  await g.remove(a.id); await g.tick(now + 600_000)
  assert.ok(!hub.issues[0].body.includes('first words')); assert.match(hub.issues[0].body, /second words/); assert.match(hub.issues[0].body, /my own note/)
  Object.assign(hub.issues[0], { state: 'closed', closed_at: new Date(now).toISOString() })
  await g.tick(now + 31 * DAY)
  assert.ok(!hub.issues[0].body.includes('second words')); assert.match(hub.issues[0].body, /my own note/); assert.equal(hub.issues[0].state, 'closed')
  const calls = hub.calls.length; await g.tick(now + 32 * DAY); assert.equal(hub.calls.length, calls)
})

test('stops at 500 a day, and at ten new issues a day', async () => {
  for (let i = 0; i < 12; i++) await g.post(problem({ port: `game-${i}` }), { ip: ip() })
  const now = Date.now()
  for (let i = 0; i < 4; i++) await g.tick(now + i)
  assert.equal(hub.issues.length, 10)
  await g.tick(now + DAY); assert.equal(hub.issues.length, 12)
  await g.db.prepare('UPDATE days SET accepted = 500').run()
  assert.equal((await g.post(play(), { ip: ip() })).code, 429)
})

test('an issue made without an answer is found again, not made twice', async () => {
  await g.post(problem())
  hub.next = (method) => (method === 'POST' ? 'made, no answer' : null)
  await g.tick()
  assert.equal(hub.issues.length, 1); assert.equal((await g.one('SELECT issue FROM problems')).issue, null)
  hub.next = null
  // A player's text with another problem's mark in it isn't mistaken for it.
  hub.issues.push({ number: 2, state: 'open', title: 'x', body: `text\n${hub.issues[0].body}`, labels: [] })
  await g.tick(Date.now() + 1000)
  assert.equal(made(), 1); assert.equal((await g.one('SELECT issue FROM problems')).issue, 1)
})

test('no answer and no issue: it is made on the next run', async () => {
  await g.post(problem())
  hub.next = () => 'nothing'; await g.tick(); assert.equal(hub.issues.length, 0)
  hub.next = () => ({ status: 502 }); await g.tick(Date.now() + 1000); assert.equal(hub.issues.length, 0)
  hub.next = null; await g.tick(Date.now() + 2000)
  assert.equal(hub.issues.length, 1)
})

test("GitHub's limit is respected", async () => {
  await g.post(problem())
  hub.next = () => ({ status: 403, headers: { 'retry-after': '1800' } }); await g.tick()
  const calls = hub.calls.length
  hub.next = null; await g.tick(Date.now() + 10 * 60_000); assert.equal(hub.calls.length, calls)
  await g.tick(Date.now() + 31 * 60_000); assert.equal(hub.issues.length, 1)
})

test('a withdrawn key loses no report, and the maintainers hear of it once', async () => {
  hub.badKey = true
  await g.post(problem()); for (let i = 0; i < 6; i++) await g.tick(Date.now() + i * 1000)
  assert.equal(hub.issues.length, 0); assert.equal((await g.post(play())).status, 'accepted')
  hub.badKey = false
  for (let i = 6; i < 9; i++) await g.tick(Date.now() + i * 1000)
  assert.deepEqual(hub.issues.map((i) => i.title), ['[Crash] some-game: java.lang.IllegalStateException: code 12', 'The report gateway needs a look'])
  assert.match(hub.issues[1].body, /GitHub answered 401/)
})

test('two runs at once: only one writes', async () => {
  for (let i = 0; i < 4; i++) await g.post(problem({ port: `game-${i}` }), { ip: ip() })
  const now = Date.now()
  await Promise.all([g.tick(now), g.tick(now), g.tick(now)])
  assert.equal(new Set(hub.issues.map((i) => i.title)).size, hub.issues.length)
  await g.tick(now + 1000); assert.equal(hub.issues.length, 4)
  await g.db.prepare("UPDATE settings SET value = ? WHERE name = 'lease'").bind(String(now + 16 * 60_000)).run()
  await g.post(problem({ port: 'late' }), { ip: ip() })
  await g.tick(now + 2000); assert.equal(hub.issues.length, 4)
  await g.tick(now + 17 * 60_000); assert.equal(hub.issues.length, 5)
})

test('runs that are cut off are noticed after an hour, and one alone is not', async () => {
  const now = Date.now(); let at = now
  // What a run leaves behind when Cloudflare ends it halfway: the lease it took.
  const cutOff = () => g.db.prepare("UPDATE settings SET value = ? WHERE name = 'lease'").bind(String(at + 16 * 60_000)).run()
  const trouble = async () => (await g.one("SELECT value FROM settings WHERE name = 'trouble'")).value
  await cutOff(); at += 20 * 60_000; await g.tick(at)
  assert.equal(await trouble(), ''); assert.equal(hub.issues.length, 0); assert.ok(g.logs.some((l) => l.includes('cut off')))
  hub.badKey = true
  await g.post(problem()); await cutOff(); at += 20 * 60_000; await g.tick(at); await cutOff(); at += 20 * 60_000; await g.tick(at)
  assert.match(await trouble(), /^6 runs/); assert.equal((await g.status()).stuck, true)
  hub.badKey = false
  await cutOff(); at += 20 * 60_000; await g.tick(at)
  assert.deepEqual(hub.issues.map((i) => i.title).slice(1), ['The report gateway needs a look']); assert.match(hub.issues[1].body, /cut off/)
  assert.equal(await trouble(), ''); assert.equal((await g.status()).stuck, undefined)
})

test('numbers change once a day, and what a maintainer wrote stays', async () => {
  const now = Date.now()
  await g.post(problem()); await g.tick(now)
  hub.issues[0].body += '\n\nMine'; hub.issues[0].title = 'Better title'
  await g.post(problem(), { ip: ip() }); await g.tick(now + HOUR); assert.match(hub.issues[0].body, /Reports: 1\n/)
  await g.tick(now + DAY + HOUR)
  assert.match(hub.issues[0].body, /Reports: 2\n/); assert.ok(hub.issues[0].body.endsWith('Mine')); assert.equal(hub.issues[0].title, 'Better title')
})

test('a closed issue stays closed; a newer version gets one label', async () => {
  const now = Date.now()
  await g.post(problem()); await g.tick(now)
  Object.assign(hub.issues[0], { state: 'closed', closed_at: new Date(now - 1000).toISOString() })
  const text = hub.issues[0].body
  await g.post(problem(), { ip: ip() }); await g.db.prepare('UPDATE problem_versions SET first = 1').run()
  await g.tick(now + 2 * DAY)
  assert.deepEqual(hub.issues[0].labels, ['from players', 'crash'])
  await g.post(problem({ release: 'v2' }), { ip: ip() }); await g.tick(now + 4 * DAY)
  await g.post(problem({ release: 'v3' }), { ip: ip() }); await g.tick(now + 6 * DAY)
  assert.deepEqual(hub.issues[0].labels, ['from players', 'crash', 'came back'])
  assert.equal(hub.issues[0].state, 'closed'); assert.equal(hub.issues[0].body, text); assert.equal(hub.issues.length, 1)
})

test('an issue deleted on GitHub is not made again', async () => {
  const now = Date.now()
  await g.post(problem()); await g.tick(now); hub.issues.length = 0
  await g.post(problem(), { ip: ip() }); await g.tick(now + 2 * DAY); await g.tick(now + 4 * DAY)
  assert.equal(hub.issues.length, 0); assert.equal((await g.one('SELECT state FROM problems')).state, 'gone')
})

test('a deleted report is gone and cannot come back', async () => {
  const p = play({ words: 'remember me' }); await g.post(p)
  assert.equal((await g.remove(p.id)).status, 'deleted'); assert.equal((await g.remove(p.id)).code, 404)
  assert.ok(!(await g.stored()).includes('remember me'))
  assert.equal((await g.post(p)).status, 'duplicate')
})

test('reports go after 30 days and addresses after one, also while switched off', async () => {
  await g.post(problem({ words: 'remember me' })); const now = Date.now()
  await g.db.prepare("UPDATE settings SET value = 'no' WHERE name = 'open'").run()
  await g.tick(now + 2 * DAY)
  assert.equal((await g.one('SELECT sender FROM reports')).sender, null); assert.equal((await g.all('SELECT * FROM senders')).length, 0)
  await g.tick(now + 31 * DAY)
  assert.equal((await g.all('SELECT * FROM reports')).length, 0); assert.equal((await g.all('SELECT * FROM problems')).length, 0)
  assert.equal(hub.calls.length, 0)
})

test('the off switch stops taking reports, but not deleting them', async () => {
  const p = play(); await g.post(p); assert.deepEqual(await g.status(), { open: true, consent: 1 })
  await g.db.prepare("UPDATE settings SET value = 'no' WHERE name = 'open'").run()
  assert.deepEqual(await g.status(), { open: false, consent: 1 })
  assert.deepEqual(await g.post(play()), { code: 503, retry: '86400', status: 'off' })
  assert.equal((await g.remove(p.id)).status, 'deleted')
})

test('nothing private gets into the database, the log or an issue', async () => {
  const words = [
    'mail jane@example.com, steam 76561198000000001', 'Authorization: Bearer hunter2hunter2', 'https://me:hunter2@site.example/a?code=hunter2', '/storage/emulated/0/Janes stuff/x.z64', 'C:\\Users\\Jane\\x',
    'token=hunter2', 'my address 203.0.113.77', '@someone [x](javascript:hunter) ![x](https://a.example/p.png) <img src=x>', '```\nout of the block @someone\n```',
  ].join('\n')
  const sent = problem({ words, error: 'open /storage/emulated/0/Jane.iso: failed with token=hunter2', stack: `x: jane@example.com\n\tat a.b.C.run(C.kt:1)\nCookie: hunter2`, model: 'jane@example.com' })
  assert.equal((await g.post(sent, { ip: '203.0.113.9' })).status, 'accepted')
  await g.post({ ...play(), hunter2: 'jane' }, { ip: '203.0.113.9' }); await g.post(null, { raw: '{"hunter2": jane', ip: '203.0.113.9' })
  await g.tick()
  assert.equal(hub.issues.length, 1)
  const everything = await g.stored() + JSON.stringify(hub.issues) + JSON.stringify(g.logs)
  for (const no of ['jane', 'Jane', 'hunter2', '7656119', '203.0.113', KEYS.github.slice(40, 80)]) assert.ok(!everything.includes(no), no)
  assert.ok(g.logs.length >= 2)
  // Outside the blocks there's nothing a player wrote.
  const outside = hub.issues[0].body.replace(/^(`{3,})text\n[\s\S]*?\n\1$/gm, '')
  assert.ok(!/someone|img|javascript|example/.test(outside), outside)
})

test('without its keys, or without its database, it says "later"', async () => {
  const bare = await gateway(hub, { SENDER_KEY: '' })
  try {
    assert.deepEqual(await bare.post(play()), { code: 503, retry: '3600', status: 'later' })
    await bare.db.prepare('DROP TABLE settings').run()
    assert.equal((await bare.post(play())).code, 503)
  } finally { await bare.stop() }
})

test('takes the key in both forms', async () => {
  const other = await gateway(hub, { GITHUB_KEY: KEYS.pkcs8 })
  try { await other.post(problem()); await other.tick(); assert.equal(hub.issues.length, 1) } finally { await other.stop() }
})
