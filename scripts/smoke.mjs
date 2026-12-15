import { existsSync } from 'node:fs'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdtemp, readFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { randomUUID, randomBytes } from 'node:crypto'
import { createServer } from 'node:net'
import { fileURLToPath } from 'node:url'
import { signature } from './demo-alert.mjs'
import { parseEnv } from 'node:util'

const root = resolve(fileURLToPath(new URL('..', import.meta.url)))
const appJar = process.env.ONCALL_APP_JAR ?? (existsSync(join(root, 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar')) ? join(root, 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar') : join(root, 'alert-service/target/alert-service-0.1.0-SNAPSHOT-exec.jar'))
const mysqlMode = process.argv.includes('--mysql')
if (mysqlMode) {
  const productionSettings = parseEnv(await readFile(join(root, '.local', '.env'), 'utf8'))
  if (productionSettings.ONCALL_NOTIFICATION_ENABLED === 'true') throw new Error('正式通知已启用，禁止共享业务库运行合成告警smoke；请使用隔离数据库或H2模式。')
  process.loadEnvFile(join(root, '.local', '.env'))
}
const runId = randomUUID()
const smokeService = 'smoke-' + runId
const smokeTitle = '真实联调连接池告警 ' + runId
const backendPort = Number(process.env.ONCALL_SMOKE_BACKEND_PORT ?? '18081')
const frontendPort = Number(process.env.ONCALL_SMOKE_FRONTEND_PORT ?? '15174')
const base = 'http://127.0.0.1:' + backendPort
const webBase = 'http://127.0.0.1:' + frontendPort
const password = randomBytes(24).toString('hex')
const secret = randomBytes(32).toString('hex')
const authorization = 'Basic ' + Buffer.from('admin:' + password).toString('base64')
const localDirectory = await mkdtemp(join(tmpdir(), 'oncall-smoke-'))
const java = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : 'java'
const children = new Set()
const output = new Map()
const environment = { ...process.env, ONCALL_NOTIFICATION_ENABLED: 'false', SERVER_PORT: String(backendPort), ONCALL_BACKEND_URL: base, ONCALL_ADMIN_PASSWORD: password,
  ONCALL_OPERATOR_PASSWORD: randomBytes(24).toString('hex'), ONCALL_WEBHOOK_SECRET: secret,
  ONCALL_WORKER_ENABLED: 'true', ONCALL_MESSAGING_MODE: process.argv.includes('--rocketmq') ? 'rocketmq' : 'local', SPRING_PROFILES_ACTIVE: mysqlMode ? 'mysql' : 'local', SPRING_DATASOURCE_URL: mysqlMode ? process.env.ONCALL_DB_URL : 'jdbc:h2:file:' + join(localDirectory, 'db').replaceAll('\\', '/') + ';MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE;WRITE_DELAY=0' }
const delay = ms => new Promise(resolve => setTimeout(resolve, ms))

async function assertPortFree(port) {
  const server = createServer()
  server.listen(port, '127.0.0.1')
  await once(server, 'listening')
  await new Promise(resolve => server.close(resolve))
}
function start(command, args, cwd = root) {
  const child = spawn(command, args, { cwd, env: environment, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
  children.add(child)
  output.set(child, '')
  for (const stream of [child.stdout, child.stderr]) stream.on('data', data => output.set(child, (output.get(child) + data).slice(-12000)))
  return child
}
async function stop(child) {
  if (!child || child.exitCode !== null) return
  const exited = once(child, 'exit')
  child.kill()
  await exited
  children.delete(child)
}
async function ready(url, child) {
  for (let attempt = 0; attempt < 100; attempt++) {
    if (child.exitCode !== null) {
      let detail = output.get(child)
      for (const [key, value] of Object.entries(environment)) if (/PASSWORD|SECRET|TOKEN|WECOM_WEBHOOK/i.test(key) && value) detail = detail.replaceAll(value, '[REDACTED]')
      throw new Error('测试服务提前退出：' + detail)
    }
    try { if ((await fetch(url, { signal: AbortSignal.timeout(1000) })).ok) return } catch { /* Wait for startup. */ }
    await delay(250)
  }
  throw new Error('测试服务启动超时')
}
async function api(path, options = {}) {
  const response = await fetch(base + '/api/v1' + path, { ...options,
    signal: AbortSignal.timeout(10000), headers: { Authorization: authorization,
      'Content-Type': 'application/json', 'X-OnCall-Client': 'web', ...options.headers } })
  assert.equal(response.status, 200, '后台接口应返回200: ' + path)
  return (await response.json()).data
}
async function deliver(body) {
  const timestamp = new Date().toISOString(), nonce = randomUUID()
  const response = await fetch(base + '/api/v1/alerts/webhook/generic-demo', { method: 'POST', body,
    signal: AbortSignal.timeout(10000), headers: { 'Content-Type': 'application/json',
      'X-OnCall-Timestamp': timestamp, 'X-OnCall-Nonce': nonce, 'X-OnCall-Signature': signature(secret, timestamp, nonce, body) } })
  assert.equal(response.status, 202)
  return (await response.json()).data
}

let backend, frontend, browser
try {
  await assertPortFree(backendPort)
  await assertPortFree(frontendPort)
  backend = start(java, ['-jar', appJar])
  await ready(base + '/actuator/health', backend)
  const now = new Date().toISOString()
  const body = JSON.stringify({ sourceEventId: 'smoke-' + randomUUID(), status: 'FIRING', severity: 'P1',
    title: smokeTitle, alertName: 'MYSQL_POOL_EXHAUSTED', service: smokeService,
    environment: 'dev', cluster: 'smoke-local', namespace: 'oncall-smoke', instance: 'pod-1', startsAt: now, occurredAt: now })
  assert.equal((await deliver(body)).duplicateDelivery, false)
  assert.equal((await deliver(body)).duplicateDelivery, true)
  if (process.argv.includes('--stress')) {
    for (let index = 2; index < 1000; index++) assert.equal((await deliver(body)).duplicateDelivery, true)
    console.log('重复投递校验完成：1000次同业务事件投递。')
    const multiService = smokeService + '-multi'
    await Promise.all(Array.from({ length: 50 }, (_, index) => deliver(JSON.stringify({ ...JSON.parse(body),
      sourceEventId: 'multi-' + runId + '-' + index, service: multiService, instance: 'pod-' + index,
      title: '并发聚合校验 ' + runId }))))
    let multi
    for (let attempt = 0; attempt < 160; attempt++) {
      multi = await api('/incidents?service=' + encodeURIComponent(multiService))
      if (multi.total === 1 && multi.items[0].alertCount === 50) break
      await delay(250)
    }
    assert.equal(multi.total, 1)
    assert.equal(multi.items[0].alertCount, 50)
    assert.equal((await api('/incidents/' + multi.items[0].incidentId + '/alerts')).length, 50)
    console.log('并发聚合校验完成：50个不同实例形成1个Incident及50条关联。')
  }
  let page
  for (let attempt = 0; attempt < 120; attempt++) { page = await api('/incidents?service=' + encodeURIComponent(smokeService)); if (page.total === 1) break; await delay(250) }
  assert.equal(page.total, 1)
  const incident = page.items[0]
  assert.equal(incident.alertCount, 1)
  assert.equal((await api('/incidents/' + incident.incidentId + '/alerts')).length, 1)
  assert.ok(Array.isArray(await api('/admin/outbox')))
  if (process.argv.includes('--metrics')) {
    const rejected = await fetch(base + '/api/v1/alerts/webhook/generic-demo', {
      method: 'POST', body,
      headers: {
        'Content-Type': 'application/json', 'X-OnCall-Timestamp': new Date().toISOString(),
        'X-OnCall-Nonce': randomUUID(), 'X-OnCall-Signature': 'invalid',
      },
      signal: AbortSignal.timeout(5000),
    })
    assert.equal(rejected.status, 401)
    const scrape = await fetch(base + '/actuator/prometheus', {
      headers: { Authorization: authorization }, signal: AbortSignal.timeout(5000),
    })
    assert.equal(scrape.status, 200)
    const bodyText = await scrape.text()
    function value(metric, labels = '') {
      const prefix = metric + labels + ' '
      const row = bodyText.split('\n').find(line => line.startsWith(prefix))
      assert.ok(row, '缺少指标 ' + prefix)
      return Number(row.slice(prefix.length).split(' ')[0])
    }
    const uniqueEvents = process.argv.includes('--stress') ? 51 : 1
    assert.ok(value('oncall_ingest_requests_total') >= uniqueEvents + 2)
    assert.ok(value('oncall_ingest_duplicate_total') >= 1)
    assert.ok(value('oncall_ingest_rejected_total', '{reason="401"}') >= 1)
    assert.ok(value('oncall_incident_list_latency_seconds_count') >= 1)
    assert.ok(value('oncall_incident_aggregation_latency_seconds_count') >= uniqueEvents)
    assert.ok(value('oncall_mq_consume_attempts_total', '{outcome="processed"}') >= uniqueEvents)
    assert.ok(value('oncall_outbox_publish_attempts_total', '{outbox="alert",outcome="success"}') >= uniqueEvents)
    console.log('真实 HTTP 与 Prometheus 指标核验通过，含拒绝、重复、聚合与 Outbox。')
  }
  const { chromium } = await import('../oncall-web/node_modules/@playwright/test/index.mjs')
  frontend = start(process.execPath, ['node_modules/vite/bin/vite.js', '--host', '127.0.0.1', '--port', String(frontendPort), '--strictPort'], join(root, 'oncall-web'))
  await ready(webBase, frontend)
  browser = await chromium.launch({ channel: 'msedge', headless: true })
  const tab = await browser.newPage()
  await tab.goto(webBase)
  await tab.getByLabel('用户名', { exact: true }).fill('admin')
  await tab.getByLabel('密码', { exact: true }).fill(password)
  await tab.getByRole('button', { name: '登录工作台' }).click()
  await tab.getByRole('heading', { name: '事件工作台', exact: true }).waitFor()
  await tab.getByRole('button', { name: smokeTitle, exact: true }).click()
  const dialog = tab.getByRole('dialog')
  await dialog.getByLabel('处理说明').fill('真实浏览器联调确认认领')
  await dialog.getByRole('button', { name: '确认并认领', exact: true }).click()
  await dialog.getByText('确认并认领成功').waitFor()
  assert.equal((await api('/incidents/' + incident.incidentId)).status, 'ACKNOWLEDGED')
  await browser.close(); browser = null
  await stop(frontend)
  await stop(backend)
  backend = start(java, ['-jar', appJar])
  await ready(base + '/actuator/health', backend)
  const restored = await api('/incidents/' + incident.incidentId)
  assert.equal(restored.status, 'ACKNOWLEDGED')
  assert.equal(restored.version, 1)
  assert.equal((await api('/incidents?service=' + encodeURIComponent(smokeService))).total, 1)
  assert.equal((await api('/incidents/' + incident.incidentId + '/timeline')).length, 3)
  console.log((mysqlMode ? 'MySQL模式：' : 'H2模式：') + '真实联调通过：签名接入、重复投递、异步聚合、浏览器登录/详情/认领、重启持久化均通过。')
} finally {
  if (browser) await browser.close()
  for (const child of children) await stop(child)
}
