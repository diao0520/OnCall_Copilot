import { existsSync } from 'node:fs'
import assert from 'node:assert/strict'
import { spawn, execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { once } from 'node:events'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { parseEnv } from 'node:util'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { randomBytes, randomUUID, createHash } from 'node:crypto'
import { signature } from './demo-alert.mjs'
const execute = promisify(execFile)
const root = fileURLToPath(new URL('..', import.meta.url))
const appJar = process.env.ONCALL_APP_JAR ?? (existsSync(join(root, 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar')) ? join(root, 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar') : join(root, 'alert-service/target/alert-service-0.1.0-SNAPSHOT-exec.jar'))
process.loadEnvFile(join(root, '.local', '.env'))
const validation = parseEnv(await readFile(join(root, '.local', '.env.mq-validation'), 'utf8'))
for (const key of ['ONCALL_DB_URL','ONCALL_DB_USER','ONCALL_DB_PASSWORD']) process.env[key] = validation[key]
const databaseUrl = new URL(process.env.ONCALL_DB_URL.replace(/^jdbc:/,''))
if (databaseUrl.hostname !== '127.0.0.1' || databaseUrl.pathname !== '/oncall_mq_validation' || process.env.ONCALL_DB_USER !== 'oncall_mq_validation') throw new Error('专项验收必须使用独立本机验证库和验证账号')
const topic = 'oncall-validation-alert', group = 'oncall-validation-consumer'
const runtime = join(root, '.local/rocketmq-runtime')
const java = join(process.env.JAVA_HOME, 'bin/java.exe')
const javac = join(process.env.JAVA_HOME, 'bin/javac.exe')
const id = randomUUID().replaceAll('-', '')
const base = 'http://127.0.0.1:18083'
const password = randomBytes(24).toString('hex'), secret = randomBytes(32).toString('hex')
const token = randomBytes(24).toString('hex')
const auth = 'Basic ' + Buffer.from('admin:' + password).toString('base64')
const environment = { ...process.env, SERVER_PORT: '18083', SPRING_PROFILES_ACTIVE: 'mysql',
  ONCALL_ADMIN_PASSWORD: password, ONCALL_WEBHOOK_SECRET: secret, ONCALL_NOTIFICATION_ENABLED: 'false',
  ONCALL_MQ_CONSUME_TIMEOUT_SECONDS: '1', ONCALL_MESSAGING_MODE: 'rocketmq', ONCALL_MQ_NAMESRV: '127.0.0.1:19876', ONCALL_MQ_TOPIC: topic, ONCALL_MQ_CONSUMER_GROUP: group, ONCALL_MQ_CONSUMER_ENABLED: 'true', ONCALL_WORKER_ENABLED: 'true',
  ONCALL_SKYWALKING_FORWARDER_TOKEN: token, ONCALL_SKYWALKING_BACKEND: base, ONCALL_SKYWALKING_FORWARDER_PORT: '18084' }
for (const key of Object.keys(environment)) if (key.startsWith('SPRING_DATASOURCE_')) delete environment[key]
environment.SPRING_DATASOURCE_URL = validation.ONCALL_DB_URL
environment.SPRING_DATASOURCE_USERNAME = validation.ONCALL_DB_USER
environment.SPRING_DATASOURCE_PASSWORD = validation.ONCALL_DB_PASSWORD
delete environment.SPRING_APPLICATION_JSON
const children = new Set(), logs = new Map()
const delay = ms => new Promise(resolve => setTimeout(resolve, ms))
const mysql = process.env.ONCALL_MYSQL_CLIENT ?? 'D:/data/phpstudy_pro/Extensions/MySQL8.0.12/bin/mysql.exe'
async function sql(query) {
  const result = await execute(mysql, ['--no-defaults', '--protocol=TCP', '--host=127.0.0.1', '--port=3306', '--user=oncall_mq_validation', '--database=oncall_mq_validation', '--batch', '--raw', '--skip-column-names', '--execute=' + query],
    { env: { ...process.env, MYSQL_PWD: process.env.ONCALL_DB_PASSWORD }, windowsHide: true, timeout: 15000 })
  return result.stdout.trim()
}
function start(command, args) {
  const child = spawn(command, args, { cwd: root, env: environment, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
  children.add(child); logs.set(child, '')
  for (const stream of [child.stdout, child.stderr]) stream.on('data', value => logs.set(child, (logs.get(child) + value).slice(-20000)))
  return child
}
function detail(child) {
  let result = logs.get(child)
  for (const [key, value] of Object.entries(environment)) if (/PASSWORD|SECRET|TOKEN|WECOM_WEBHOOK/i.test(key) && value) result = result.replaceAll(value, '[REDACTED]')
  return result
}
async function stop(child) { if (child.exitCode !== null) return; const ended = once(child, 'exit'); child.kill(); await ended; children.delete(child) }
async function poll(action, predicate, label, attempts = 100) {
  for (let index = 0; index < attempts; index++) { const result = await action(); if (predicate(result)) return result; await delay(500) }
  throw new Error('等待超时：' + label)
}
async function api(path) {
  const response = await fetch(base + '/api/v1' + path, { headers: { Authorization: auth }, signal: AbortSignal.timeout(10000) })
  assert.equal(response.status, 200)
  return (await response.json()).data
}
async function incident(service, count) { return poll(() => api('/incidents?service=' + service), value => value.total === 1 && value.items[0].alertCount === count, 'Incident聚合') }
function body(service) { const now = new Date().toISOString(); return JSON.stringify({ sourceEventId: randomUUID(), status: 'FIRING', severity: 'SEV2', title: 'MQ可靠性校验 ' + id, alertName: 'MQ_VERIFY', service, environment: 'dev', cluster: 'mq-validation', namespace: 'mq-validation', instance: 'pod-1', startsAt: now, occurredAt: now }) }
async function ingest(payload) {
  const timestamp = new Date().toISOString(), nonce = randomUUID()
  const response = await fetch(base + '/api/v1/alerts/webhook/generic-demo', { method: 'POST', body: payload, signal: AbortSignal.timeout(10000),
    headers: { 'Content-Type': 'application/json', 'X-OnCall-Timestamp': timestamp, 'X-OnCall-Nonce': nonce, 'X-OnCall-Signature': signature(secret, timestamp, nonce, payload) } })
  assert.equal(response.status, 202)
}
async function envelope(service) {
  const row = await sql("SELECT o.event_id,o.alert_event_id FROM outbox_event o JOIN alert_event e ON e.id=o.alert_event_id WHERE e.service='" + service + "' ORDER BY o.created_at LIMIT 1")
  const [eventId, aggregateId] = row.split('\t')
  assert.ok(eventId && aggregateId)
  return { eventId, eventType: 'ALERT_RECEIVED', schemaVersion: 1, aggregateType: 'ALERT', aggregateId, aggregateVersion: 1, occurredAt: new Date().toISOString(), producer: 'alert-service' }
}
const classes = join(root, '.local/validation-classes')
const classpath = classes + ';' + join(runtime, 'lib/*')
async function probe(mode, topic, key, payload) {
  const args = ['-Drocketmq.home.dir=' + runtime, '-Duser.home=' + runtime, '-cp', classpath, 'OnCallMqProbe', mode, '127.0.0.1:19876', topic, key]
  if (payload !== undefined) args.push(payload)
  const result = await execute(java, args, { windowsHide: true, timeout: 20000, maxBuffer: 1024 * 1024 })
  return result.stdout
}
async function broker(action) { await execute('pwsh', ['-NoProfile', '-File', join(root, 'scripts/rocketmq-local.ps1'), '-Action', action], { windowsHide: true, timeout: 60000, maxBuffer: 1024 * 1024 }) }
let faultIndexCreated = false, blockerEvent, brokerOffline = false
try {
  assert.equal(await sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='oncall_mq_validation' AND ENGINE<>'InnoDB'"), '0')
  await mkdir(classes, { recursive: true })
  await execute(javac, ['-cp', join(runtime, 'lib/*'), '-d', classes, join(root, 'scripts/java/OnCallMqProbe.java')], { windowsHide: true, timeout: 30000 })
  let app = start(java, ['-jar', appJar])
  await poll(async () => { if (app.exitCode !== null) throw new Error(detail(app)); try { return (await fetch(base + '/actuator/health', { signal: AbortSignal.timeout(1000) })).ok } catch { return false } }, value => value, '后端启动')
  const proxy = start(process.execPath, ['scripts/skywalking-forwarder.mjs'])
  await poll(async () => { if (proxy.exitCode !== null) throw new Error(detail(proxy)); try { return (await fetch('http://127.0.0.1:18084/missing')).status === 404 } catch { return false } }, Boolean, '签名代理启动')
  const skyService = 'mqsky-' + id
  const batch = JSON.stringify([1, 2].map(index => ({ scopeId: 1, scope: 'SERVICE', name: skyService, id0: 'catalog-' + index, id1: '', ruleName: 'service_resp_time_rule', alarmMessage: 'MQ SkyWalking验证', startTime: Date.now(), tags: [] })))
  for (let index = 0; index < 2; index++) {
    const response = await fetch('http://127.0.0.1:18084/skywalking', { method: 'POST', body: batch, headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token }, signal: AbortSignal.timeout(10000) })
    assert.equal(response.status, 202)
  }
  const sky = (await incident(skyService, 2)).items[0]
  const original = await envelope(skyService)
  const timeline = (await api('/incidents/' + sky.incidentId + '/timeline')).length
  assert.match(await probe('send', topic, original.eventId, JSON.stringify(original)), /ONCALL_SEND_STATUS=SEND_OK/)
  await delay(1500)
  assert.equal((await api('/incidents/' + sky.incidentId)).alertCount, 2)
  assert.equal((await api('/incidents/' + sky.incidentId + '/timeline')).length, timeline)
  assert.equal(await sql("SELECT COUNT(*) FROM notification_task WHERE incident_id='" + sky.incidentId + "'"), '1')
  console.log('通过：SkyWalking签名转发、整批重复投递、真实MQ重投及通知任务去重。')
  const poison = 'not-json-' + id, hash = createHash('sha256').update(poison).digest('hex')
  await probe('send', topic, 'poison-' + id, poison)
  await poll(() => sql("SELECT COUNT(*) FROM mq_quarantine WHERE message_key='" + hash + "'"), value => value === '1', '毒消息隔离')
  const healthy = 'mqhealthy-' + id
  await ingest(body(healthy)); await incident(healthy, 1)
  console.log('通过：真实Broker毒消息隔离，后续正常告警继续消费。')
  await broker('broker-stop'); brokerOffline = true
  const outage = 'mqoutage-' + id
  await ingest(body(outage))
  await poll(() => sql("SELECT o.attempts FROM outbox_event o JOIN alert_event e ON e.id=o.alert_event_id WHERE e.service='" + outage + "'"), value => Number(value) >= 1, 'Broker停机发布重试')
  assert.equal(await sql("SELECT COUNT(*) FROM incident WHERE service='" + outage + "'"), '0')
  await broker('broker-start'); brokerOffline = false
  await incident(outage, 1)
  console.log('通过：Broker停机时接入仍202，重启后积压形成唯一Incident。')
  await stop(app)
  environment.ONCALL_WORKER_ENABLED = 'false'
  app = start(java, ['-jar', appJar])
  await poll(async () => { if (app.exitCode !== null) throw new Error(detail(app)); try { return (await fetch(base + '/actuator/health', { signal: AbortSignal.timeout(1000) })).ok } catch { return false } }, Boolean, '消费故障专用实例启动')
  const failure = 'mqfail-' + id
  await sql('ALTER TABLE processed_event ADD UNIQUE INDEX oncall_validation_event_guard(event_id)')
  faultIndexCreated = true
  await ingest(body(failure))
  const failed = await envelope(failure)
  await sql("INSERT INTO processed_event(event_id,consumer_group,processed_at) VALUES('" + failed.eventId + "','validation-blocker',CURRENT_TIMESTAMP)")
  blockerEvent = failed.eventId
  assert.match(await probe('send', topic, failed.eventId, JSON.stringify(failed)), /ONCALL_SEND_STATUS=SEND_OK/)
  await sql("UPDATE outbox_event SET status='PUBLISHED',published_at=CURRENT_TIMESTAMP,send_attempts=send_attempts+1 WHERE event_id='" + failed.eventId + "'")
  await poll(async () => { const output = await probe('query', '%DLQ%' + group, failed.eventId); const match = /ONCALL_QUERY_COUNT=(\d+)/.exec(output); return match ? Number(match[1]) : 0 }, value => value >= 1, 'Broker消费死信', 40)
  assert.equal(await sql("SELECT COUNT(*) FROM incident WHERE service='" + failure + "'"), '0')
  await sql('ALTER TABLE processed_event DROP INDEX oncall_validation_event_guard')
  faultIndexCreated = false
  await sql("DELETE FROM processed_event WHERE consumer_group='validation-blocker' AND event_id='" + failed.eventId + "'")
  blockerEvent = null
  await probe('send', topic, failed.eventId, JSON.stringify(failed))
  await incident(failure, 1)
  await sql("INSERT INTO reliability_audit(id,actor_id,action,target_id,reason,created_at) VALUES('" + randomUUID() + "','validation-harness','BROKER_DLQ_REPLAY_TEST','" + failed.eventId + "','Controlled validation index removed; replay retained original eventId',CURRENT_TIMESTAMP)")
  console.log('通过：消费事务失败有限重试进入真实Broker DLQ，移除故障后保留eventId重放成功。')
  assert.equal(await sql("SELECT COUNT(*) FROM notification_task WHERE incident_id IN (SELECT id FROM incident WHERE service IN ('" + skyService + "','" + healthy + "','" + outage + "','" + failure + "'))"), '4')
  console.log('RocketMQ可靠性验收全部通过；真实企业微信保持关闭。')
} finally {
  const cleanupErrors = []
  async function cleanup(label, action) { try { await action() } catch { cleanupErrors.push(label) } }
  if (faultIndexCreated) await cleanup('validation index', () => sql('ALTER TABLE processed_event DROP INDEX oncall_validation_event_guard'))
  if (blockerEvent) await cleanup('validation marker', () => sql("DELETE FROM processed_event WHERE consumer_group='validation-blocker' AND event_id='" + blockerEvent + "'"))
  if (brokerOffline) await cleanup('broker recovery', () => broker('broker-start'))
  for (const child of children) {
    if (logs.get(child)) await cleanup('sanitized validation log', () => writeFile(join(runtime, 'validation-' + id + '-' + child.pid + '.log'), detail(child), 'utf8'))
    await cleanup('validation process', () => stop(child))
  }
  if (cleanupErrors.length) throw new Error('验收清理未完成：' + cleanupErrors.join(', '))
}
