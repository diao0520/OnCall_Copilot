import { createHmac, randomUUID } from 'node:crypto'
import { pathToFileURL } from 'node:url'

export function signature(secret, timestamp, nonce, body) {
  return 'sha256=' + createHmac('sha256', secret).update(timestamp + '\n' + nonce + '\n').update(body).digest('hex')
}

export async function main() {
  const secret = process.env.ONCALL_WEBHOOK_SECRET
  if (!secret || secret.length < 32) throw new Error('请设置至少 32 字符的 ONCALL_WEBHOOK_SECRET')
  const repetitions = Number(process.env.ONCALL_DEMO_REPETITIONS ?? '1')
  if (!Number.isInteger(repetitions) || repetitions < 1 || repetitions > 1000) throw new Error('重投次数须为 1～1000')
  const baseUrl = process.env.ONCALL_API_URL ?? 'http://127.0.0.1:8080'
  const cycle = new Date().toISOString()
  const body = JSON.stringify({
    sourceEventId: 'demo-' + randomUUID(), status: 'FIRING', severity: 'P1',
    title: 'MySQL 连接池耗尽', alertName: 'MYSQL_POOL_EXHAUSTED', service: 'order-service',
    environment: 'dev', cluster: 'demo-local', namespace: 'oncall-demo', instance: 'order-01',
    startsAt: cycle, occurredAt: cycle,
  })
  for (let index = 0; index < repetitions; index++) {
    const timestamp = new Date().toISOString()
    const nonce = randomUUID()
    const response = await fetch(baseUrl + '/api/v1/alerts/webhook/generic-demo', {
      method: 'POST', signal: AbortSignal.timeout(10000), body,
      headers: { 'Content-Type': 'application/json', 'X-OnCall-Timestamp': timestamp,
        'X-OnCall-Nonce': nonce, 'X-OnCall-Signature': signature(secret, timestamp, nonce, body) },
    })
    if (response.status !== 202) throw new Error('告警投递失败 HTTP ' + response.status + ': ' + await response.text())
  }
  console.log('演示告警投递完成：' + repetitions + ' 次投递，共用一个业务事件 ID。请在工作台刷新查看。')
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch(error => { console.error(error.message); process.exitCode = 1 })
}
