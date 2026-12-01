import { execFile } from 'node:child_process'
import { appendFile, mkdir, writeFile } from 'node:fs/promises'
import { dirname, join, resolve } from 'node:path'
import { promisify } from 'node:util'

const execute = promisify(execFile)
const lockIntervalMs = 1000
const brokerIntervalMs = 30_000
const hikariMetrics = ['active', 'idle', 'pending', 'max', 'timeout']
const lockColumns = [
  'requestingThreadId', 'requestingConnectionId', 'blockingThreadId', 'blockingConnectionId',
  'schema', 'table', 'index', 'lockType', 'requestingLockMode', 'blockingLockMode',
]

function errorResult(error) {
  return { error: error.stderr?.trim() || error.message }
}

function createMysqlSampler(sql, db) {
  const schema = Buffer.from(db, 'utf8').toString('hex')
  const query = `
    SELECT w.REQUESTING_THREAD_ID, requester.PROCESSLIST_ID,
           w.BLOCKING_THREAD_ID, blocker.PROCESSLIST_ID,
           requested.OBJECT_SCHEMA, requested.OBJECT_NAME, requested.INDEX_NAME,
           requested.LOCK_TYPE, requested.LOCK_MODE, blocking.LOCK_MODE
    FROM performance_schema.data_lock_waits AS w
    JOIN performance_schema.data_locks AS requested
      ON requested.ENGINE = w.ENGINE AND requested.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
    LEFT JOIN performance_schema.data_locks AS blocking
      ON blocking.ENGINE = w.ENGINE AND blocking.ENGINE_LOCK_ID = w.BLOCKING_ENGINE_LOCK_ID
    LEFT JOIN performance_schema.threads AS requester ON requester.THREAD_ID = w.REQUESTING_THREAD_ID
    LEFT JOIN performance_schema.threads AS blocker ON blocker.THREAD_ID = w.BLOCKING_THREAD_ID
    WHERE requested.OBJECT_SCHEMA = CONVERT(X'${schema}' USING utf8mb4)
  `
  let enabled
  return async () => {
    if (enabled === undefined) {
      const [[value]] = await sql('SELECT @@performance_schema')
      enabled = String(value) === '1'
    }
    if (!enabled) return { error: 'MySQL Performance Schema 未启用' }

    const rows = await sql(query)
    return { lockWaits: rows.map(row => Object.fromEntries(lockColumns.map((column, index) => {
      const value = row[index]
      return [column, value == null || value === 'NULL' ? null : String(value)]
    }))) }
  }
}

async function sampleHikari(base, headers) {
  const metrics = await Promise.all(hikariMetrics.map(async metric => {
    try {
      const url = new URL('/actuator/metrics/hikaricp.connections.' + metric, base)
      const response = await fetch(url, { headers, redirect: 'error', signal: AbortSignal.timeout(1500) })
      if (!response.ok) {
        await response.body?.cancel()
        return [metric, { error: 'HTTP ' + response.status }]
      }
      const { measurements } = await response.json()
      const value = measurements?.find(sample => sample.statistic === (metric === 'timeout' ? 'COUNT' : 'VALUE'))?.value
      return [metric, Number.isFinite(value) ? value : { error: '指标缺少有效数值' }]
    } catch (error) {
      return [metric, errorResult(error)]
    }
  }))
  return Object.fromEntries(metrics)
}

function createBrokerSampler(output) {
  const { CAP_MQ_HOME, CAP_MQ_JAVA = 'java', ONCALL_MQ_NAMESRV, CAP_GROUP } = process.env
  if (!CAP_MQ_HOME) return null
  if (!/^127\.0\.0\.1:\d+$/.test(ONCALL_MQ_NAMESRV ?? '') ||
      !/^oncall-capacity-[a-z0-9-]+$/.test(CAP_GROUP ?? '')) {
    console.warn('容量采样：Broker 需要回环 NameServer 和隔离消费组，已跳过。')
    return null
  }

  const home = resolve(CAP_MQ_HOME)
  const args = [
    '--add-opens=java.base/java.nio=ALL-UNNAMED',
    '--add-opens=java.base/sun.nio.ch=ALL-UNNAMED',
    '-Drocketmq.home.dir=' + home, '-Duser.home=' + resolve(output),
    '-cp', join(home, 'lib', '*'), 'org.apache.rocketmq.tools.command.MQAdminStartup',
    'consumerProgress', '-n', ONCALL_MQ_NAMESRV, '-g', CAP_GROUP,
  ]
  return async () => {
    const { stdout, stderr } = await execute(CAP_MQ_JAVA, args, {
      timeout: 10_000, maxBuffer: 1024 * 1024, windowsHide: true,
    })
    return { group: CAP_GROUP, stdout: stdout.trim(), stderr: stderr.trim() }
  }
}

function startSampler(file, intervalMs, sample) {
  let inFlight
  const ready = mkdir(dirname(file), { recursive: true }).then(() => writeFile(file, ''))
  function tick() {
    if (inFlight) return
    const sampledAt = new Date().toISOString()
    inFlight = ready.then(async () => {
      const result = await sample().catch(errorResult)
      await appendFile(file, JSON.stringify({ sampledAt, finishedAt: new Date().toISOString(), ...result }) + '\n')
    }).catch(error => {
      clearInterval(timer)
      console.warn('容量采样无法写入 ' + file + '：' + error.message)
    }).finally(() => { inFlight = undefined })
  }

  const timer = setInterval(tick, intervalMs)
  timer.unref()
  tick()
  return async () => {
    clearInterval(timer)
    await inFlight
  }
}

// CAP_TX.connectionId 对应 PROCESSLIST_ID。连接池会复用连接，按采样时间和事务日志共同对齐。
export function startLockSampling(config, sql) {
  if (process.env.CAP_LOCK_SAMPLE !== '1') return async () => {}

  const { base, db, output } = config
  const password = process.env.CAP_ADMIN_PASSWORD
  const headers = password ? { Authorization: 'Basic ' + Buffer.from('admin:' + password).toString('base64') } : {}
  const sampleMysql = createMysqlSampler(sql, db)
  const sampleBroker = createBrokerSampler(output)
  const stopLocks = startSampler(join(output, 'lock-samples.jsonl'), lockIntervalMs, async () => {
    const [mysql, hikari] = await Promise.all([sampleMysql().catch(errorResult), sampleHikari(base, headers)])
    const notification = process.env.CAP_OUTBOX_SAMPLE === '1'
      ? await sql("SELECT status,COUNT(*),MAX(TIMESTAMPDIFF(MICROSECOND,created_at,CURRENT_TIMESTAMP(6)))/1000 FROM notification_task GROUP BY status").catch(errorResult)
      : null
    return { mysql, hikari, notification }
  })
  const stopBroker = sampleBroker && startSampler(join(output, 'broker-samples.jsonl'), brokerIntervalMs, sampleBroker)
  return async function stop() {
    await Promise.all([stopLocks(), stopBroker?.()])
  }
}
