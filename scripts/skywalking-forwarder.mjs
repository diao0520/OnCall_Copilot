import { createServer } from 'node:http'
import { randomUUID, timingSafeEqual } from 'node:crypto'
import { signature } from './demo-alert.mjs'

const token = process.env.ONCALL_SKYWALKING_FORWARDER_TOKEN
const secret = process.env.ONCALL_WEBHOOK_SECRET
if (!token || token.length < 24 || !secret || secret.length < 32) throw new Error('请配置独立的转发令牌和合法的Webhook签名密钥')
const port = Number(process.env.ONCALL_SKYWALKING_FORWARDER_PORT ?? '18082')
const backend = new URL(process.env.ONCALL_SKYWALKING_BACKEND ?? 'http://127.0.0.1:8080')
if (backend.protocol !== 'http:' || !['127.0.0.1', 'localhost'].includes(backend.hostname) || backend.username || backend.password) throw new Error('本地签名代理仅可转发至本机HTTP后端')
const endpoint = new URL('/api/v1/alerts/webhook/skywalking-demo', backend)
const expected = Buffer.from('Bearer ' + token)
let active = 0
const server = createServer(async (request, response) => {
  const respond = (status, text) => { if (!response.headersSent) response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' }); response.end(text) }
  if (request.method !== 'POST' || request.url !== '/skywalking') { respond(404, '{}'); return }
  const supplied = Buffer.from(request.headers.authorization ?? '')
  if (supplied.length !== expected.length || !timingSafeEqual(supplied, expected)) { respond(401, '{}'); return }
  if (!String(request.headers['content-type'] ?? '').toLowerCase().startsWith('application/json')) { respond(415, '{}'); return }
  if (active >= 10) { respond(429, '{}'); return }
  active++
  try {
    let size = 0
    const chunks = []
    for await (const chunk of request) {
      size += chunk.length
      if (size > 1024 * 1024) { respond(413, '{}'); return }
      chunks.push(chunk)
    }
    const body = Buffer.concat(chunks), timestamp = new Date().toISOString(), nonce = randomUUID()
    const result = await fetch(endpoint, { method: 'POST', body, redirect: 'error', signal: AbortSignal.timeout(10000),
      headers: { 'Content-Type': 'application/json', 'X-OnCall-Timestamp': timestamp, 'X-OnCall-Nonce': nonce,
        'X-OnCall-Signature': signature(secret, timestamp, nonce, body) } })
    const payload = await result.text()
    respond(result.status, payload.length <= 65536 ? payload : '{}')
  } catch { respond(502, '{"code":"FORWARDING_FAILED"}') }
  finally { active-- }
})
server.requestTimeout = 15000
server.headersTimeout = 10000
server.listen(port, '127.0.0.1', () => console.log('SkyWalking本机签名代理已启动，端口 ' + port + '，入口 /skywalking'))
for (const event of ['SIGINT', 'SIGTERM']) process.on(event, () => server.close())
