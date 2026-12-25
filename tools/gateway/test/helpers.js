// A gateway on this computer with a real local database, and a pretend GitHub that can be made to misbehave.
import { createServer } from 'node:http'
import { createVerify, generateKeyPairSync, randomUUID } from 'node:crypto'
import { readFileSync, readdirSync } from 'node:fs'
import { Miniflare, convertV4MiniflareOptions } from 'miniflare'

const root = new URL('../', import.meta.url)
const file = (name) => readFileSync(new URL(name, root), 'utf8')
const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 })
export const KEYS = { github: privateKey.export({ type: 'pkcs1', format: 'pem' }), pkcs8: privateKey.export({ type: 'pkcs8', format: 'pem' }) }
export const REPO = 'someone/reports'

export async function pretendGitHub() {
  const hub = { issues: [], calls: [], tokens: 0, next: null, badKey: false }
  const server = createServer((request, response) => {
    let sent = ''
    request.on('data', (d) => { sent += d })
    request.on('end', () => {
      const url = new URL(request.url, 'http://hub'); const body = sent ? JSON.parse(sent) : null
      const send = (status, value, headers = {}) => { response.writeHead(status, { 'content-type': 'application/json', ...headers }); response.end(JSON.stringify(value)) }
      hub.calls.push({ method: request.method, path: url.pathname, body })
      const token = request.headers.authorization?.replace('Bearer ', '')
      if (url.pathname === '/app/installations/7/access_tokens') {
        const [head, claim, signature] = token.split('.')
        const right = createVerify('RSA-SHA256').update(`${head}.${claim}`).verify(publicKey, signature, 'base64url')
        const { iss, iat, exp } = JSON.parse(Buffer.from(claim, 'base64url'))
        if (!right || hub.badKey || iss !== '42' || exp - iat > 600) return send(401, {})
        hub.tokens++
        return send(201, { token: 'for-an-hour' })
      }
      if (token !== 'for-an-hour') return send(401, {})
      const way = hub.next?.(request.method, url.pathname)
      if (way === 'nothing') return request.socket.destroy()
      if (way?.status) return send(way.status, {}, way.headers)
      const number = Number(/\/issues\/(\d+)/.exec(url.pathname)?.[1]); const issue = hub.issues[number - 1]
      if (request.method === 'POST' && url.pathname === `/repos/${REPO}/issues`) {
        const made = { number: hub.issues.length + 1, state: 'open', closed_at: null, title: body.title, body: body.body, labels: body.labels, updated: Date.now() }
        hub.issues.push(made)
        return way === 'made, no answer' ? request.socket.destroy() : send(201, made)
      }
      if (request.method === 'GET' && url.pathname === `/repos/${REPO}/issues`) return send(200, [...hub.issues].reverse().slice((url.searchParams.get('page') - 1) * 100).slice(0, 100))
      if (!issue) return send(404, {})
      if (request.method === 'PATCH') Object.assign(issue, body)
      if (request.method === 'POST') issue.labels.push(...body.labels)
      return send(200, issue)
    })
  })
  await new Promise((done) => server.listen(0, '127.0.0.1', done))
  hub.url = `http://127.0.0.1:${server.address().port}`
  hub.stop = () => { server.closeAllConnections(); return new Promise((done) => server.close(done)) }
  return hub
}

export async function gateway(hub, more = {}) {
  const logs = []
  const mf = new Miniflare(convertV4MiniflareOptions({
    rootPath: new URL('.', root).pathname.replace(/^\/(\w:)/, '$1'), modules: ['src/index.js', 'src/report.js', 'src/github.js', 'src/clean.js'].map((path) => ({ type: 'ESModule', path })),
    compatibilityDate: '2026-12-17', d1Databases: { DB: 'test' }, handleStructuredLogs: ({ message }) => logs.push(message),
    bindings: { GITHUB_API: hub?.url ?? 'http://127.0.0.1:9', GITHUB_REPO: REPO, GITHUB_APP: '42', GITHUB_INSTALLATION: '7', GITHUB_KEY: KEYS.github, SENDER_KEY: 'only for tests', ...more },
  }))
  const db = await mf.getD1Database('DB')
  for (const name of readdirSync(new URL('migrations/', root)).sort()) {
    const sql = file(`migrations/${name}`).replace(/--.*$/gm, '')
    await db.batch(sql.split(';').map((s) => s.trim()).filter(Boolean).map((s) => db.prepare(s)))
  }
  await db.prepare("UPDATE settings SET value = 'yes' WHERE name = 'open'").run()
  const g = {
    mf, db, logs,
    post: async (report, { ip = '203.0.113.5', raw } = {}) => {
      const r = await mf.dispatchFetch('http://gateway/v1/reports', { method: 'POST', body: raw ?? JSON.stringify(report), headers: { 'cf-connecting-ip': ip } })
      return { code: r.status, retry: r.headers.get('retry-after'), ...(await r.json()) }
    },
    remove: async (id) => { const r = await mf.dispatchFetch(`http://gateway/v1/reports/${id}`, { method: 'DELETE' }); return { code: r.status, ...(await r.json()) } },
    status: async () => (await mf.dispatchFetch('http://gateway/v1/status')).json(),
    tick: async (now = Date.now()) => (await mf.getWorker()).scheduled({ scheduledTime: new Date(now), cron: '*/10 * * * *' }),
    all: async (sql, ...values) => (await db.prepare(sql).bind(...values).all()).results,
    one: async (sql, ...values) => db.prepare(sql).bind(...values).first(),
    /** Everything the service stored, as one text. */
    stored: async () => {
      let out = ''
      for (const t of ['reports', 'problems', 'problem_versions', 'senders', 'days', 'settings']) out += JSON.stringify(await g.all(`SELECT * FROM ${t}`))
      return out
    },
    stop: () => mf.dispose(),
  }
  return g
}

export const play = (more = {}) => ({
  v: 1, consent: 1, id: randomUUID(), kind: 'play', port: 'some-game', release: 'v1.2.3.4', app: '0.4.2', model: 'Pocket 5', android: '13', gpu: 'Adreno (TM) 650', result: 'PROBLEMS', problems: ['SOUND'], ...more,
})
export const problem = (more = {}) => ({
  v: 1, consent: 1, id: randomUUID(), kind: 'problem', port: 'some-game', release: 'v1', app: '0.4.2', model: 'Pocket 5', android: '13', type: 'crash', abi: 'arm64-v8a', engine: 'Unity 6000.0.73f1',
  error: 'java.lang.IllegalStateException: code 12', stack: 'java.lang.IllegalStateException: code 12\n\tat a.b.C.run(C.kt:31)\n\tat a.b.D.go(D.kt:9)', ...more,
})
/** From another sender each time. */
let last = 0
export const ip = () => { last++; return `198.51.${last >> 8}.${last & 255}` }
