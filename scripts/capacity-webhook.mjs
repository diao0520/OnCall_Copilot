import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { createHmac, randomUUID } from 'node:crypto'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { availableParallelism, cpus, hostname, platform, totalmem, arch } from 'node:os'
import { performance, monitorEventLoopDelay } from 'node:perf_hooks'
import { setTimeout as delay } from 'node:timers/promises'
import { promisify } from 'node:util'
import { join } from 'node:path'

const execute = promisify(execFile)
const config = {
  base: process.env.CAP_BASE ?? 'http://127.0.0.1:18130',
  source: process.env.CAP_SOURCE ?? 'capacity-synthetic',
  db: process.env.CAP_DB_NAME,
  mysql: process.env.CAP_MYSQL_EXE,
  port: +(process.env.CAP_MYSQL_PORT ?? 13328),
  user: process.env.CAP_MYSQL_USER ?? 'root',
  output: process.env.CAP_OUTPUT,
  rates: (process.env.CAP_RATES ?? '10,100,250,500').split(',').map(Number),
  warmup: +(process.env.CAP_WARMUP_SECONDS ?? 5),
  duration: +(process.env.CAP_SAMPLE_SECONDS ?? 20),
  drain: +(process.env.CAP_DRAIN_SECONDS ?? 45),
  requestsPerMinute: +(process.env.CAP_REQUESTS_PER_MINUTE ?? 1500),
  maxBacklog: +(process.env.CAP_MAX_BACKLOG ?? 5000),
  maxInflight: 800,
  errorFraction: 0.1,
  requestTimeoutMs: 5000,
  bodyBytes: 512,
}
const waitForMqReadiness = process.env.CAP_MQ_READINESS === '1'
const sourceCount = Number(process.env.CAP_SOURCE_COUNT ?? 1)
const holdMs = Number(process.env.CAP_SOURCE_HOLD_MS ?? 0)
assert.ok(Number.isInteger(sourceCount) && sourceCount >= 1 && sourceCount <= 8)
assert.ok(Number.isInteger(holdMs) && holdMs >= 0 && holdMs <= 3000)
const { CAP_SECRET: secret, CAP_BROKER_VERSION, CAP_TOPIC, CAP_GROUP, CAP_BUILD } = process.env
assert.match(config.base, /^http:\/\/127\.0\.0\.1:\d+$/)
assert.match(config.db ?? '', /^oncall_capacity_[a-z0-9_]+$/)
assert.match(config.source, /^capacity-[a-z0-9-]{1,30}$/)
assert.ok(config.mysql && config.output && secret?.length >= 32 && CAP_TOPIC?.startsWith('oncall-capacity-') &&
  CAP_GROUP?.startsWith('oncall-capacity-') && CAP_BUILD && CAP_BROKER_VERSION)
assert.ok(config.rates.every(rate => Number.isInteger(rate) && rate > 0 && rate <= 500))
assert.ok(config.duration >= 5 && config.warmup >= 0 && config.drain > 0)

async function sql(query) {
  const { stdout } = await execute(config.mysql,
    ['--no-defaults', '--protocol=TCP', '--host=127.0.0.1', '--port=' + config.port,
      '--user=' + config.user, '--database=' + config.db, '--batch', '--raw', '--skip-column-names',
      '--execute=' + query],
    { env: { ...process.env, MYSQL_PWD: process.env.CAP_MYSQL_PASSWORD ?? '' },
      windowsHide: true, timeout: 12000, maxBuffer: 16 * 1024 * 1024 })
  return stdout.trim().split(/\r?\n/).filter(Boolean).map(line => line.split('\t'))
}

function percentile(values, percentile) {
  const sorted = [...values].sort((first, second) => first - second)
  return sorted.length ? +sorted[Math.ceil(sorted.length * percentile) - 1].toFixed(3) : null
}

function distribution(values) {
  return { count: values.length, p50: percentile(values, 0.5), p95: percentile(values, 0.95), p99: percentile(values, 0.99) }
}

const run = randomUUID().slice(0, 8)
await mkdir(config.output, { recursive: true })
const ready = await fetch(config.base + '/actuator/health')
assert.equal(ready.status, 200)
const [[databaseVersion, database, collation, poolLimit]] = await sql(
  'SELECT VERSION(),DATABASE(),@@collation_database,@@max_connections')
const migrations = await sql('SELECT version,description,success FROM flyway_schema_history ORDER BY installed_rank')
assert.ok(migrations.length && migrations.every(row => row[2] === '1'))
const seedGate = process.env.CAP_SEED_GATE ?? 'business'
assert.ok(['business', 'open', 'limited'].includes(seedGate))
if (seedGate !== 'business') {
  const [[existing]] = await sql('SELECT COUNT(*) FROM notification_task')
  assert.equal(+existing, 0, '积压夹具只能写入空的隔离数据库')
  await sql(`START TRANSACTION;
    SELECT id FROM notification_policy_gate WHERE id=1 FOR UPDATE;
    INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,first_occurred_at,last_observed_at)
    WITH RECURSIVE sequence AS (SELECT 1 AS ordinal UNION ALL SELECT ordinal+1 FROM sequence WHERE ordinal<300)
    SELECT UUID(),CONCAT('capacity-seed-',ordinal),'Capacity backlog','SEV2','OPEN','capacity-fixture','dev','capacity','synthetic',NOW(6),NOW(6) FROM sequence;
    INSERT INTO notification_task(id,incident_id,kind,status,message_text,next_attempt_at,created_at)
    SELECT UUID(),id,'INCIDENT_CREATED','PENDING','Capacity fixture',NOW(6),NOW(6) FROM incident WHERE service='capacity-fixture';
    UPDATE notification_channel_gate SET next_allowed_at=NOW(6) + INTERVAL ${seedGate === 'limited' ? 600 : 0} SECOND WHERE channel='WECOM';
    COMMIT;`)
}
const sources = Array.from({ length: sourceCount }, (_, index) => index ? config.source + '-s' + index : config.source)
for (const source of sources) await sql("INSERT INTO alert_source(code,enabled) VALUES ('" + source +
  "',TRUE) ON DUPLICATE KEY UPDATE enabled=TRUE")
const matchingDependencyRule = process.env.CAP_DEPENDENCY_RULE === 'matching'
const dependencyRule = process.env.CAP_DEPENDENCY_RULE === '1'
if (dependencyRule) {
  await sql("INSERT INTO dependency_rule(id,version,enabled,primary_service,primary_alert,dependent_service,dependent_alert,environment,cluster_name,window_seconds,suppress_created)" +
    " VALUES(UUID(),0,TRUE,'capacity-rule-primary','CAPACITY','capacity-rule-dependent','CAPACITY','dev','capacity',120,TRUE)")
}
const report = {
  dependencyRule, matchingDependencyRule, sourceCount, holdMs, waitForMqReadiness,
  run, startedAt: new Date().toISOString(), config, build: CAP_BUILD, seedGate,
  broker: { version: CAP_BROKER_VERSION, topic: CAP_TOPIC, group: CAP_GROUP },
  database: { version: databaseVersion, database, collation, maxConnections: +poolLimit, migrations },
  host: { name: hostname(), platform: platform(), arch: arch(), cpu: cpus()[0]?.model,
    logical: cpus().length, available: availableParallelism(), ramBytes: totalmem(), node: process.version },
  tiers: [],
}
await writeFile(join(config.output, 'webhook.json'), JSON.stringify(report, null, 2) + '\n')

const eventJoins = " FROM alert_event e LEFT JOIN outbox_event o ON o.alert_event_id=e.id" +
  " LEFT JOIN incident_alert_rel rel ON rel.event_id=e.id" +
  " LEFT JOIN processed_event p ON p.event_id=o.event_id AND p.consumer_group='" + CAP_GROUP + "'"
assert.match(CAP_GROUP, /^[a-z0-9-]+$/)
const sourceList = sources.map(source => "'" + source + "'").join(',')
const filter = prefix => " WHERE e.source_code IN (" + sourceList + ") AND e.source_event_id LIKE '" + prefix + "%'"
async function progress(prefix) {
  const [row] = await sql("SELECT COUNT(*), COUNT(rel.incident_id), COUNT(p.event_id)," +
    "COALESCE(SUM(CASE WHEN o.status='PUBLISHED' THEN 1 ELSE 0 END),0)," +
    " COALESCE(MAX(CASE WHEN o.status IN ('PENDING','PUBLISHING') THEN TIMESTAMPDIFF(MICROSECOND,e.received_at,NOW(6)) END),0)," +
    " COALESCE(MAX(CASE WHEN p.event_id IS NULL THEN TIMESTAMPDIFF(MICROSECOND,e.received_at,NOW(6)) END),0)" +
    eventJoins + filter(prefix))
  return { events: +row[0], related: +row[1], processed: +row[2], published: +row[3],
    oldestUnpublishedMs: +row[4] / 1000, oldestUnprocessedMs: +row[5] / 1000, observedAt: Date.now() }
}

function payload(prefix, index, occurredAt) {
  const event = {
    sourceEventId: prefix + String(index).padStart(7, '0'), status: 'FIRING', severity: 'SEV2',
    title: 'Capacity ', alertName: 'CAPACITY', service: prefix + String(Math.floor(index / 3)).padStart(7, '0'),
    environment: 'dev', cluster: 'capacity', namespace: 'synthetic',
    instance: 'pod-' + index % 3, startsAt: occurredAt, occurredAt,
  }
  event.title += 'x'.repeat(config.bodyBytes - Buffer.byteLength(JSON.stringify(event)))
  return JSON.stringify(event)
}

async function submitWebhook(source, body, requestId) {
  const timestamp = new Date().toISOString()
  const nonce = randomUUID()
  const signature = createHmac('sha256', secret).update(timestamp + '\n' + nonce + '\n' + body).digest('hex')
  try {
    const response = await fetch(config.base + '/api/v1/alerts/webhook/' + source, {
      method: 'POST', body, signal: AbortSignal.timeout(config.requestTimeoutMs),
      headers: { 'Content-Type': 'application/json', 'X-Request-Id': requestId, 'X-OnCall-Timestamp': timestamp,
        'X-OnCall-Nonce': nonce, 'X-OnCall-Signature': 'sha256=' + signature },
    })
    const result = await response.json()
    return { status: response.status, code: result?.code }
  } catch (error) {
    return { status: 0, code: error.name }
  }
}

function queueReadiness(log, rows) {
  const events = new Map(rows.map(([sourceEventId, id, status, committed]) =>
    [id, { sourceEventId, id, status, committed: committed === '1', acks: [], deliveries: [] }]))
  const assignments = new Map()
  for (const line of log.split(/\r?\n/)) {
    const marker = /\b(CAP_MQ_ACK|CAP_MQ_DELIVERY|CAP_MQ_QUEUE|CAP_STAGE) /.exec(line)
    if (!marker) continue
    const [id, ...fields] = line.slice(marker.index + marker[0].length).trim().split(/\s+/)
    if (marker[1] === 'CAP_MQ_QUEUE') {
      const [queue, commitOffset, cachedMessages] = fields
      assignments.set(queue, { sampledAtEpochMs: +id, commitOffset, cachedMessages: +cachedMessages })
      continue
    }
    const event = events.get(id)
    if (!event) continue
    const [topic, broker, queue, offset, ...timing] = fields
    if (marker[1] === 'CAP_MQ_ACK' && topic === CAP_TOPIC) {
      event.acks.push({ topic, broker, queue, offset, epochMs: +timing[0], nano: timing[1] })
    } else if (marker[1] === 'CAP_MQ_DELIVERY' && topic === CAP_TOPIC && +timing[1] >= 0) {
      event.deliveries.push({ topic, broker, queue, offset, retry: +timing[0], pullEpochMs: +timing[1],
        pullNano: timing[2], listenerNano: timing[3], businessProxyNano: timing[4] })
    } else if (marker[1] === 'CAP_STAGE' && topic === 'commit') {
      event.commitEpochMs ??= +broker
    }
  }
  const queueEvidence = {}
  for (const event of events.values()) {
    if (event.status !== 'PUBLISHED' || !event.committed || !event.commitEpochMs) continue
    for (const ack of event.acks) {
      const delivery = event.deliveries.find(delivery =>
        delivery.topic === ack.topic && delivery.broker === ack.broker && delivery.queue === ack.queue &&
        delivery.offset === ack.offset && delivery.pullEpochMs <= event.commitEpochMs)
      const assignment = assignments.get(ack.queue)
      if (delivery && assignment && /^[0-3]$/.test(ack.queue)) {
        queueEvidence[ack.queue] ??= { eventId: event.id, sourceEventId: event.sourceEventId,
          ack, delivery, commitEpochMs: event.commitEpochMs, assignment }
      }
    }
  }
  return { events: [...events.values()], queueEvidence }
}

async function awaitMqReadiness() {
  const prefix = run + '-ready-'
  const startedAt = Date.now()
  const requests = []
  let nextBatchAt = performance.now()
  const deadline = performance.now() + 90_000
  const file = join(config.output, 'mq-readiness.json')
  let evidence = { startedAt: new Date(startedAt).toISOString(), topic: CAP_TOPIC, group: CAP_GROUP,
    status: 'waiting', requests }
  try {
    assert.match(CAP_GROUP, /^[a-z0-9-]+$/)
    while (performance.now() < deadline) {
      if (performance.now() >= nextBatchAt && requests.length < 32) {
        const origin = new Date().toISOString()
        for (let next = requests.length + 8; requests.length < next;) {
          const index = requests.length
          const requestId = prefix + 'r-' + index
          const startedAtEpochMs = Date.now()
          const response = await submitWebhook(config.source, payload(prefix, index, origin), requestId)
          requests.push({ requestId, startedAtEpochMs, finishedAtEpochMs: Date.now(), ...response })
          if (response.status !== 202) {
            throw new Error('RocketMQ 就绪消息接入失败，HTTP ' + response.status + '，请求 ' + requestId)
          }
        }
        nextBatchAt = performance.now() + 5000
      }
      const rows = await sql("SELECT e.source_event_id,o.event_id,o.status,p.event_id IS NOT NULL" +
        eventJoins + filter(prefix) + " ORDER BY e.source_event_id")
      const log = await readFile(join(config.output, 'app.stdout.log'), 'utf8')
      const state = queueReadiness(log, rows)
      evidence = { ...evidence, ...state }
      if (Object.keys(state.queueEvidence).length === 4 && state.events.length === requests.length &&
          state.events.every(event => event.status === 'PUBLISHED' && event.committed && event.commitEpochMs)) {
        evidence = { ...evidence, status: 'ready', readyAt: new Date().toISOString() }
        return evidence
      }
      await delay(500)
    }
    throw new Error('RocketMQ 就绪等待超过 90 秒，已确认队列 ' +
      Object.keys(evidence.queueEvidence ?? {}).join(','))
  } catch (error) {
    evidence = { ...evidence, status: 'failed', failedAt: new Date().toISOString(), error: error.message }
    throw error
  } finally {
    await writeFile(file, JSON.stringify(evidence, null, 2) + '\n')
  }
}

async function load(prefix, rate, seconds, origin, offset) {
  const totals = { sent: 0, bad: 0 }
  const records = []
  const inFlight = new Set()
  const started = performance.now()
  const startedAtEpochMs = Date.now()
  const latch = monitorEventLoopDelay({ resolution: 20 })
  latch.enable()
  let stop
  let backlogCheck = Promise.resolve()
  let lastCheck = started
  const samples = []
  async function request(index, scheduled) {
    const duplicate = index % 10 === 9
    const eventIndex = duplicate ? index - 1 : index
    const source = sources[Math.floor(eventIndex / 3) % sourceCount]
    const body = payload(prefix, eventIndex, origin)
    const requestId = prefix + 'r-' + index
    const begin = performance.now()
    const { status, code } = await submitWebhook(source, body, requestId)
    if (status !== 202) totals.bad++
    records.push({ requestId, duplicate, status, code, startedMs: +(begin - started).toFixed(3),
      finishedMs: +(performance.now() - started).toFixed(3), latencyMs: +(performance.now() - begin).toFixed(3),
      schedulingLagMs: +(begin - scheduled).toFixed(3) })
  }
  for (let sequence = 0; sequence < seconds * rate && !stop;) {
    const now = performance.now()
    if (now - started >= seconds * 1000) break
    if (now - lastCheck >= 2000) {
      lastCheck = now
      backlogCheck = progress(prefix).then(snapshot => {
        samples.push(snapshot)
        if (snapshot.events - snapshot.related > config.maxBacklog) stop = 'backlog'
      }).catch(error => { stop = 'database-observer'; samples.push({ message: error.message }) })
    }
    if (records.length >= 100 && totals.bad / records.length > config.errorFraction) { stop = 'error-rate'; break }
    if (inFlight.size >= config.maxInflight) { stop = 'in-flight'; break }
    const target = started + sequence * 1000 / rate
    if (target > now) { await delay(Math.max(1, target - now)); continue }
    const next = request(offset + sequence, target).finally(() => inFlight.delete(next))
    inFlight.add(next)
    totals.sent++
    sequence++
  }
  const sendingMs = stop ? performance.now() - started : seconds * 1000
  await Promise.all(inFlight)
  await backlogCheck
  latch.disable()
  return { records, samples, stop: stop ?? null, sendingMs, startedAtEpochMs, eventLoopP99ms: latch.percentile(99) / 1e6 }
}

const stopDiagnostics = process.env.CAP_DIAGNOSTICS === '1'
  ? await (await import('./capacity-diagnostics.mjs')).startCapacityDiagnostics(config, sql)
  : async () => {}
const stopSampling = process.env.CAP_LOCK_SAMPLE === '1'
  ? (await import('./capacity-lock-samples.mjs')).startLockSampling(config, sql)
  : () => {}
try {
if (waitForMqReadiness) {
  const evidence = await awaitMqReadiness()
  report.mqReadiness = { status: evidence.status, readyAt: evidence.readyAt, probeCount: evidence.requests.length }
  await writeFile(join(config.output, 'webhook.json'), JSON.stringify(report, null, 2) + '\n')
}
for (const rate of config.rates) {
  const phase = run + '-r' + rate + '-'
  const stamp = new Date().toISOString()
  if (config.warmup) await load(phase + 'w-', Math.min(rate, 10), config.warmup, stamp, 0)
  const prefix = phase + 's-'
  if (matchingDependencyRule) {
    await sql("INSERT INTO dependency_rule(id,version,enabled,primary_service,primary_alert,dependent_service,dependent_alert,environment,cluster_name,window_seconds,suppress_created)" +
      " VALUES(UUID(),0,TRUE,'" + prefix + "0000000','CAPACITY','" + prefix + "0000001','CAPACITY','dev','capacity',120,TRUE)")
  }
  let controlledWait
  if (holdMs) {
    controlledWait = delay(4000).then(async () => {
      const requestedAt = new Date().toISOString()
      const results = await sql("START TRANSACTION; SELECT CONNECTION_ID(),UTC_TIMESTAMP(6),code FROM alert_source WHERE code='" +
        config.source + "' FOR UPDATE; DO SLEEP(" + holdMs / 1000 +
        "); COMMIT; SELECT UTC_TIMESTAMP(6)")
      await writeFile(join(config.output, 'controlled-lock.json'), JSON.stringify({requestedAt, results, holdMs}) + '\n')
    }).catch(error => ({ error }))
  }
  const measurement = await load(prefix, rate, config.duration, stamp, 0)
  const lockResult = await controlledWait
  if (lockResult?.error) throw lockResult.error
  const stopAt = Date.now() - Math.max(0, Math.max(0, ...measurement.records.map(record => record.finishedMs)) - measurement.sendingMs)
  const drain = []
  let state
  do {
    state = await progress(prefix)
    drain.push(state)
    if (state.events === state.processed && state.events === state.related && state.events === state.published) break
    await delay(1000)
  } while (Date.now() - stopAt < config.drain * 1000)
  const events = await sql("SELECT e.source_event_id,e.id,COALESCE(o.status,'MISSING'),COALESCE(rel.incident_id,'-')," +
    "COALESCE(TIMESTAMPDIFF(MICROSECOND,e.received_at,p.processed_at),-1),COALESCE(o.attempts,0),e.instance," +
    "COALESCE(o.event_id,'-'),CAST(UNIX_TIMESTAMP(e.received_at)*1000 AS UNSIGNED)" +
    eventJoins + filter(prefix) + " ORDER BY e.source_event_id")
  const deliveries = await sql("SELECT d.request_id,e.source_event_id,d.duplicate_delivery FROM alert_delivery d" +
    " JOIN alert_event e ON e.id=d.event_id" + filter(prefix) + " ORDER BY d.request_id")
  const incidentAudit = await sql("SELECT i.id,i.alert_count,COUNT(DISTINCT n.id) FROM incident i" +
    " LEFT JOIN notification_task n ON n.incident_id=i.id WHERE i.service LIKE '" + prefix + "%'" +
    " GROUP BY i.id,i.alert_count ORDER BY i.id")
  const accepted = measurement.records.filter(record => record.status === 202)
  const capacityWindow = accepted.filter(record => record.finishedMs <= measurement.sendingMs)
  const observedIds = new Set(deliveries.map(row => row[0]))
  const statuses = {}
  for (const { status, code } of measurement.records) {
    const key = status || code || 'transport-error'
    statuses[key] = (statuses[key] ?? 0) + 1
  }
  const aggregate = events.filter(row => +row[4] >= 0 && row[3] !== '-').map(row => +row[4] / 1000)
  const censoredP95 = Math.ceil(events.length * 0.95) <= aggregate.length ? percentile(aggregate, 0.95) : null
  const summary = { requestedRps: rate, stopped: measurement.stop, durationMs: measurement.sendingMs,
    startedAtEpochMs: measurement.startedAtEpochMs,
    sent: measurement.records.length, httpStatuses: statuses, accepted: accepted.length,
    offeredRps: measurement.records.length * 1000 / measurement.sendingMs,
    response202RpsInWindow: capacityWindow.length * 1000 / measurement.sendingMs,
    webhookMs: distribution(accepted.map(record => record.latencyMs)),
    schedulingLagMs: distribution(measurement.records.map(record => record.schedulingLagMs)),
    driverEventLoopP99Ms: measurement.eventLoopP99ms, aggregationMs: distribution(aggregate),
    aggregationP95IncludingUnfinished: censoredP95, unfinished: events.length - aggregate.length,
    acceptedWithoutDelivery: accepted.filter(record => !observedIds.has(record.requestId)).length,
    timedOutButPersisted: measurement.records.filter(record => record.code === 'TimeoutError' && observedIds.has(record.requestId)).length,
    deliveries: deliveries.length, duplicateDeliveries: deliveries.filter(row => row[2] === '1').length,
    events: events.length, multiInstanceIncidents: incidentAudit.filter(row => +row[1] > 1).length,
    duplicateSideEffectRows: incidentAudit.filter(row => +row[2] !== 1).length,
    backlogAtFirstDrainPoll: drain[0].events - drain[0].related,
    drainMsUpperBound: state.events === state.related && state.events === state.processed && state.events === state.published
      ? Math.max(0, state.observedAt - stopAt) : null,
  }
  await writeFile(join(config.output, 'r' + rate + '.json'), JSON.stringify({
    summary, requests: measurement.records, queueSamples: measurement.samples, drain, events, deliveries, incidentAudit,
    eventColumns: ['sourceEventId', 'eventId', 'outboxStatus', 'incidentId', 'receiveToProcessedUs', 'attempts', 'instance',
      'outboxEventId', 'receivedEpochMs'],
    deliveryColumns: ['requestId', 'sourceEventId', 'duplicate'],
    incidentColumns: ['id', 'alertCount', 'notificationCount'],
  }) + '\n')
  report.tiers.push(summary)
  await writeFile(join(config.output, 'webhook.json'), JSON.stringify(report, null, 2) + '\n')
  console.log(JSON.stringify(summary))
  const queue = measurement.samples.filter(sample => Number.isFinite(sample.events))
  const backlog = sample => sample.events - sample.related
  const growing = queue.length >= 3 && backlog(queue.at(-1)) - backlog(queue.at(-3)) > rate
  if (measurement.stop || accepted.length / Math.max(1, measurement.records.length) < 0.9 ||
      summary.unfinished || summary.webhookMs.p95 == null || summary.webhookMs.p95 >= 300 ||
      censoredP95 == null || censoredP95 >= 2000 || growing) break
}
} finally {
  await Promise.all([stopSampling(), stopDiagnostics()])
}
