import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { clean } from '../src/clean.js'
import { Refused, block, frames, issueBody, mark, problemId, read, title, updated } from '../src/report.js'
import { play, problem } from './helpers.js'

test('cleans like PortHub does', () => {
  const cases = JSON.parse(readFileSync(new URL('../../../app/src/test/java/dev/porthub/diagnostics/cleaner-cases.json', import.meta.url), 'utf8'))
  assert.ok(cases.length > 20)
  for (const [text, want] of cases) { assert.equal(clean(text), want); assert.equal(clean(want), want) }
})

test('cleans the largest text a report can have quickly', () => {
  const start = performance.now()
  for (const c of ['a', 'a.', 'a:', '/storage/emulated/0/', 'token', '1.', 'https://', '-', 'eyJ', '/data/app/', '"', 'content://a', 'c:/users/', 'Cookie', ' ']) clean(c.repeat(Math.ceil(16384 / c.length)))
  assert.ok(performance.now() - start < 3000, `${performance.now() - start} ms`)
})

test('takes only what a report may have', () => {
  read(play()); read(problem())
  const wrong = [
    null, [], 'x', 5, {}, play({ extra: 1 }), play({ v: 2 }), play({ consent: 0 }), play({ consent: '1' }), play({ id: 'x' }), play({ port: 'Some Game' }), play({ port: '../x' }), play({ result: 'BEST' }), play({ result: undefined }),
    play({ problems: ['SMELL'] }), play({ problems: ['SOUND', 'SOUND'] }), play({ problems: 'SOUND' }), play({ model: 'a\nb' }), play({ model: 'x'.repeat(101) }), play({ model: 5 }), play({ model: '\u200b' }), play({ words: 'x'.repeat(4001) }),
    play({ stack: 'x' }), problem({ abi: 'mips' }), problem({ type: 'toString' }), JSON.parse(JSON.stringify(play()).replace('{', '{"__proto__":1,')),
  ]
  for (const w of wrong) assert.throws(() => read(w), Refused, JSON.stringify(w)?.slice(0, 200))
  assert.equal(read(play({ words: 'a\u202eb\u0000c\r\nd' })).words, 'abc\nd')
})

test('a refusal never repeats what was sent', () => {
  try { read(play({ model: 'secret\nthing' })); assert.fail() } catch (e) { assert.equal(e.message, 'model is not right') }
  try { read({ ...play(), hunter2: 1 }); assert.fail() } catch (e) { assert.ok(!e.message.includes('hunter2')) }
})

test('the same problem from different devices is one, others are not', async () => {
  const id = (more) => problemId(read(problem(more)))
  const first = await id({})
  assert.equal(await id({ error: 'java.lang.IllegalStateException: code 99', stack: problem().stack.replace('31', '77').replace('code 12', 'code 99'), release: 'v2', model: 'Other', android: '15', words: 'hi' }), first)
  const others = [{ port: 'another' }, { abi: 'armeabi-v7a' }, { type: 'setup' }, { step: 'Installing' }, { engine: undefined }, { error: 'java.lang.OutOfMemoryError' }, { stack: problem().stack.replace('a.b.C.run', 'a.b.C.stop') }]
  const ids = await Promise.all(others.map(id))
  assert.equal(new Set([first, ...ids]).size, others.length + 1)
})

test('reads the places a crash names', () => {
  assert.deepEqual(frames('x: y\n\tat a.b.C$d.<init>(Unknown Source:12)\n  #00 pc 000000000001a2b4  /system/lib64/libc.so (abort+164)\n #01 pc 0012 [app dev.porthub]/lib/arm64/liba.so'), ['a.b.C$d.<init>', 'libc.so abort', 'liba.so'])
  // As PortHub's cleaner leaves a game's own library, and one that's still inside its APK.
  assert.deepEqual(frames('#00 pc 0012  [app dev.game]/lib/arm64/libgame.so (Player::Draw()+16) (BuildId: abc123)\n#01 pc 0034  [app dev.game]/base.apk (offset 0x1000) (step+4)'), ['libgame.so Player::Draw(', 'base.apk step'])
})

test('text in an issue stays text', () => {
  const nasty = 'hi @someone\n```\n# Big\n````\n<!-- porthub:end --> <!-- porthub-problem:x -->'
  const b = block(nasty)
  assert.ok(b.startsWith('`````text\n') && b.endsWith('\n`````'))
  assert.ok(!b.includes('<!--'))
  assert.equal(title(read(problem({ error: '@someone `x` <b> #5 [link](http)' }))), '[Crash] some-game: (at)someone x b no. 5 [link](http)')
})

test("a maintainer's own words stay", () => {
  const p = { id: 'abc', port: 'p', about: JSON.stringify({ type: 'crash', abi: 'x86' }), count: 1, first: 0, last: 0 }
  const old = issueBody(p, [], []); assert.ok(old.startsWith(mark('abc')))
  const next = updated(`${old}\n\nMine`, issueBody({ ...p, count: 7 }, [], ['words']))
  assert.ok(next.endsWith('\n\nMine') && next.includes('Reports: 7') && !next.includes('Reports: 1') && next.split('porthub:end').length === 2)
  assert.equal(updated('all rewritten', old), null)
})
