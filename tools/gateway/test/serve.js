// Runs the gateway on this computer with an empty database and a pretend GitHub, for trying PortHub's side: node test/serve.js [port]
// Commands, one a line: "off", "on", "tick" (writes the issues), "show" (what is stored).
import { createServer } from 'node:http'
import { createInterface } from 'node:readline'
import { gateway, pretendGitHub } from './helpers.js'

const hub = await pretendGitHub()
const g = await gateway(hub)
const server = createServer(async (request, response) => {
  const parts = []
  for await (const part of request) parts.push(part)
  const body = Buffer.concat(parts)
  // Each from another sender, or the hourly limit would end a try early.
  const r = await g.mf.dispatchFetch(`http://gateway${request.url}`, { method: request.method, body: body.length ? body : undefined, headers: { 'cf-connecting-ip': `203.0.113.${Math.floor(Math.random() * 250)}` } })
  console.log(request.method, request.url, body.length, '->', r.status)
  response.writeHead(r.status, Object.fromEntries(r.headers)); response.end(Buffer.from(await r.arrayBuffer()))
})
server.listen(Number(process.argv[2] ?? 8787), '127.0.0.1', () => console.log('ready'))
const open = (value) => g.db.prepare("UPDATE settings SET value = ? WHERE name = 'open'").bind(value).run()
for await (const line of createInterface({ input: process.stdin })) {
  if (line === 'off' || line === 'on') await open(line === 'on' ? 'yes' : 'no')
  if (line === 'tick') { await g.tick(); for (const i of hub.issues) console.log(`#${i.number} ${i.title}\n${i.body}\n`) }
  if (line === 'show') console.log(await g.stored())
  console.log('done', line)
}
