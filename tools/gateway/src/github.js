// The few things the service does on GitHub, as a GitHub App that may only write issues in one repository.

/** GitHub said no, so nothing was made. [pause]: when to come back, if it said. */
export class GitHubSaysNo extends Error {
  constructor(status, pause) { super(`GitHub answered ${status}`); this.status = status; this.pause = pause }
}
/** No clear answer: it may or may not have happened. */
export class NoAnswer extends Error {}

const base64url = (bytes) => btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
const text = (s) => new TextEncoder().encode(s)

/** The key as GitHub gives it ("RSA PRIVATE KEY"), or in the form WebCrypto wants ("PRIVATE KEY"). */
export function keyBytes(pem) {
  const der = Uint8Array.from(atob(pem.replace(/-----[^-]+-----/g, '').replace(/\s+/g, '')), (c) => c.charCodeAt(0))
  if (!pem.includes('RSA PRIVATE KEY')) return der
  const size = (n) => (n < 128 ? [n] : n < 256 ? [0x81, n] : [0x82, n >> 8, n & 255])
  const kind = [0x02, 1, 0, 0x30, 13, 0x06, 9, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 1, 1, 1, 0x05, 0]
  const inner = [...kind, 0x04, ...size(der.length)]
  const head = [0x30, ...size(inner.length + der.length), ...inner]
  const out = new Uint8Array(head.length + der.length)
  out.set(head); out.set(der, head.length)
  return out
}

export class GitHub {
  constructor(env) { this.env = env; this.repo = `/repos/${env.GITHUB_REPO}` }

  async ask(method, path, body, token = this.token) {
    let answer
    try {
      answer = await fetch(this.env.GITHUB_API + path, {
        method, redirect: 'manual', signal: AbortSignal.timeout(10_000), body: body && JSON.stringify(body),
        headers: {
          accept: 'application/vnd.github+json', authorization: `Bearer ${token}`, 'user-agent': 'porthub-reports', 'x-github-api-version': '2022-11-28',
          ...(body && { 'content-type': 'application/json' }),
        },
      })
      if (answer.ok) return await answer.json()
      await answer.body?.cancel()
    } catch { throw new NoAnswer('GitHub did not answer') }
    if (answer.status >= 500) throw new NoAnswer(`GitHub answered ${answer.status}`)
    const wait = Number(answer.headers.get('retry-after')) * 1000
    const reset = answer.headers.get('x-ratelimit-remaining') === '0' ? Number(answer.headers.get('x-ratelimit-reset')) * 1000 : 0
    throw new GitHubSaysNo(answer.status, wait ? Date.now() + wait : reset || (answer.status === 429 ? Date.now() + 60_000 : undefined))
  }

  /** Signs in for this run, with no more rights than it needs. The token isn't kept. */
  async signIn() {
    const now = Math.floor(Date.now() / 1000)
    const claim = `${base64url(text('{"alg":"RS256","typ":"JWT"}'))}.${base64url(text(JSON.stringify({ iat: now - 60, exp: now + 300, iss: this.env.GITHUB_APP })))}`
    const key = await crypto.subtle.importKey('pkcs8', keyBytes(this.env.GITHUB_KEY), { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign'])
    const signed = `${claim}.${base64url(await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, text(claim)))}`
    const answer = await this.ask('POST', `/app/installations/${this.env.GITHUB_INSTALLATION}/access_tokens`,
      { repositories: [this.env.GITHUB_REPO.split('/')[1]], permissions: { issues: 'write' } }, signed)
    this.token = answer.token
  }

  create(title, body, labels) { return this.ask('POST', `${this.repo}/issues`, { title, body, labels }) }
  get(number) { return this.ask('GET', `${this.repo}/issues/${number}`) }
  write(number, body) { return this.ask('PATCH', `${this.repo}/issues/${number}`, { body }) }
  label(number, name) { return this.ask('POST', `${this.repo}/issues/${number}/labels`, { labels: [name] }) }

  /** The number of the issue whose text starts with [mark], among those changed since [since]. */
  async find(mark, since) {
    for (let page = 1; page <= 3; page++) {
      const list = await this.ask('GET', `${this.repo}/issues?state=all&sort=created&direction=desc&per_page=100&page=${page}&since=${new Date(since).toISOString()}`)
      const found = list.find((i) => i.body?.startsWith(mark))
      if (found) return found.number
      if (list.length < 100) return null
    }
    throw new NoAnswer('too many issues to look through')
  }
}
