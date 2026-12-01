import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { appendFile, mkdir, writeFile } from 'node:fs/promises'
import { cpus, freemem, totalmem } from 'node:os'
import { join } from 'node:path'
import { promisify } from 'node:util'

const execute = promisify(execFile)

const lockQuery = `
  SELECT JSON_OBJECT(
    'schema', requested.OBJECT_SCHEMA, 'table', requested.OBJECT_NAME,
    'index', requested.INDEX_NAME, 'lockType', requested.LOCK_TYPE,
    'requestingMode', requested.LOCK_MODE, 'blockingMode', blocking.LOCK_MODE,
    'requestingThreadId', w.REQUESTING_THREAD_ID, 'requestingConnectionId', requester.PROCESSLIST_ID,
    'blockingThreadId', w.BLOCKING_THREAD_ID, 'blockingConnectionId', blocker.PROCESSLIST_ID,
    'requestingTransactionId', w.REQUESTING_ENGINE_TRANSACTION_ID,
    'blockingTransactionId', w.BLOCKING_ENGINE_TRANSACTION_ID,
    'requestingStatementEventId', requesterStatement.EVENT_ID,
    'requestingStatementDigest', requesterStatement.DIGEST_TEXT,
    'blockingStatementEventId', blockerStatement.EVENT_ID,
    'blockingStatementDigest', blockerStatement.DIGEST_TEXT,
    'blockingStatementMs', ROUND(blockerStatement.TIMER_WAIT / 1000000000, 3),
    'blockingCommand', blocker.PROCESSLIST_COMMAND,
    'blockingState', blocker.PROCESSLIST_STATE,
    'blockingLockEventId', w.BLOCKING_EVENT_ID,
    'blockingCompletedStatement', IF(lastStatement.EVENT_ID IS NULL, NULL, JSON_OBJECT(
      'eventId', lastStatement.EVENT_ID,
      'digest', lastStatement.DIGEST_TEXT,
      'eventName', lastStatement.EVENT_NAME,
      'durationMs', ROUND(lastStatement.TIMER_WAIT / 1000000000, 3),
      'endedAtPs', CAST(lastStatement.TIMER_END AS CHAR),
      'transactionEventId', lastStatement.NESTING_EVENT_ID)),
    'blockingCurrentWait', IF(currentWait.EVENT_ID IS NULL, NULL, JSON_OBJECT(
      'eventId', currentWait.EVENT_ID,
      'eventName', currentWait.EVENT_NAME,
      'operation', currentWait.OPERATION,
      'durationMs', ROUND(currentWait.TIMER_WAIT / 1000000000, 3),
      'parentEventId', currentWait.NESTING_EVENT_ID)),
    'blockingCompletedFileWait', IF(lastFileWait.EVENT_ID IS NULL, NULL, JSON_OBJECT(
      'eventId', lastFileWait.EVENT_ID,
      'eventName', lastFileWait.EVENT_NAME,
      'operation', lastFileWait.OPERATION,
      'durationMs', ROUND(lastFileWait.TIMER_WAIT / 1000000000, 3),
      'endedAtPs', CAST(lastFileWait.TIMER_END AS CHAR),
      'parentEventId', lastFileWait.NESTING_EVENT_ID)),
    'requestingTransactionMs', ROUND(requesterTx.TIMER_WAIT / 1000000000, 3),
    'blockingTransactionMs', ROUND(blockerTx.TIMER_WAIT / 1000000000, 3))
  FROM performance_schema.data_lock_waits AS w
  JOIN performance_schema.data_locks AS requested
    ON requested.ENGINE = w.ENGINE AND requested.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
  LEFT JOIN performance_schema.data_locks AS blocking
    ON blocking.ENGINE = w.ENGINE AND blocking.ENGINE_LOCK_ID = w.BLOCKING_ENGINE_LOCK_ID
  LEFT JOIN performance_schema.threads AS requester ON requester.THREAD_ID = w.REQUESTING_THREAD_ID
  LEFT JOIN performance_schema.threads AS blocker ON blocker.THREAD_ID = w.BLOCKING_THREAD_ID
  LEFT JOIN performance_schema.events_statements_current AS requesterStatement
    ON requesterStatement.THREAD_ID = w.REQUESTING_THREAD_ID AND requesterStatement.END_EVENT_ID IS NULL
  LEFT JOIN performance_schema.events_statements_current AS blockerStatement
    ON blockerStatement.THREAD_ID = w.BLOCKING_THREAD_ID AND blockerStatement.END_EVENT_ID IS NULL
  LEFT JOIN performance_schema.events_transactions_current AS requesterTx
    ON requesterTx.THREAD_ID = w.REQUESTING_THREAD_ID AND requesterTx.STATE = 'ACTIVE'
  LEFT JOIN performance_schema.events_transactions_current AS blockerTx
    ON blockerTx.THREAD_ID = w.BLOCKING_THREAD_ID AND blockerTx.STATE = 'ACTIVE'
  LEFT JOIN LATERAL (
    SELECT EVENT_ID, EVENT_NAME, DIGEST_TEXT, TIMER_WAIT, TIMER_END, NESTING_EVENT_ID
    FROM performance_schema.events_statements_history
    WHERE THREAD_ID = w.BLOCKING_THREAD_ID AND END_EVENT_ID IS NOT NULL
      AND NESTING_EVENT_TYPE = 'TRANSACTION' AND NESTING_EVENT_ID = blockerTx.EVENT_ID
    ORDER BY EVENT_ID DESC LIMIT 1
  ) AS lastStatement ON TRUE
  LEFT JOIN LATERAL (
    SELECT EVENT_ID, EVENT_NAME, OPERATION, TIMER_WAIT, NESTING_EVENT_ID
    FROM performance_schema.events_waits_current
    WHERE THREAD_ID = w.BLOCKING_THREAD_ID AND END_EVENT_ID IS NULL
    ORDER BY EVENT_ID DESC LIMIT 1
  ) AS currentWait ON TRUE
  LEFT JOIN LATERAL (
    SELECT EVENT_ID, EVENT_NAME, OPERATION, TIMER_WAIT, TIMER_END, NESTING_EVENT_ID
    FROM performance_schema.events_waits_history
    WHERE THREAD_ID = w.BLOCKING_THREAD_ID AND END_EVENT_ID IS NOT NULL
      AND TIMER_START >= blockerTx.TIMER_START AND EVENT_NAME LIKE 'wait/io/file/%'
    ORDER BY EVENT_ID DESC LIMIT 1
  ) AS lastFileWait ON TRUE
`

const storageQuery = `
  SELECT JSON_OBJECT(
    'eventName', EVENT_NAME,
    'count', CAST(COUNT_STAR AS CHAR),
    'totalMs', ROUND(SUM_TIMER_WAIT / 1000000000, 3),
    'writeCount', CAST(COUNT_WRITE AS CHAR),
    'writeMs', ROUND(SUM_TIMER_WRITE / 1000000000, 3),
    'miscCount', CAST(COUNT_MISC AS CHAR),
    'miscMs', ROUND(SUM_TIMER_MISC / 1000000000, 3))
  FROM performance_schema.file_summary_by_event_name
  WHERE EVENT_NAME LIKE 'wait/io/file/innodb/%' OR EVENT_NAME LIKE 'wait/io/file/sql/binlog%'
  ORDER BY EVENT_NAME
`

function sampler(file, intervalMs, sample) {
  const ready = writeFile(file, '', { flag: 'wx' })
  let inFlight
  let skipped = 0
  function tick() {
    if (inFlight) {
      skipped++
      return
    }
    const sampledAt = new Date().toISOString()
    inFlight = ready.then(async () => {
      const result = await sample().catch(error => ({ error: error.message }))
      const row = { sampledAt, finishedAt: new Date().toISOString(), skipped, ...result }
      skipped = 0
      await appendFile(file, JSON.stringify(row) + '\n')
    }).catch(error => {
      clearInterval(timer)
      console.warn('诊断采样写入失败 ' + file + ' ' + error.message)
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

function mysqlSampler(db, sql) {
  assert.match(db ?? '', /^oncall_capacity_[a-z0-9_]+$/)
  let setup
  return async () => {
    if (!setup) {
      const [[version, enabled, flushLogAtCommit, syncBinlog, binaryLog], ...consumers] = await sql(`
        SELECT VERSION(), @@performance_schema, @@innodb_flush_log_at_trx_commit, @@sync_binlog, @@log_bin;
        SELECT NAME, ENABLED FROM performance_schema.setup_consumers
        WHERE NAME IN ('events_statements_current', 'events_statements_history',
          'events_transactions_current', 'events_waits_current', 'events_waits_history')
        ORDER BY NAME
      `)
      setup = { version, enabled: enabled === '1', consumers: Object.fromEntries(consumers),
        durability: { flushLogAtCommit: +flushLogAtCommit, syncBinlog: +syncBinlog, binaryLog: binaryLog === '1' } }
    }
    if (!setup.enabled) return { setup, lockWaits: null }
    const [locks, fileIo] = await Promise.all([
      sql(lockQuery + ` WHERE requested.OBJECT_SCHEMA = '${db}'`),
      sql(storageQuery),
    ])
    return {
      setup,
      lockWaits: locks.map(([row]) => JSON.parse(row)),
      globalFileIo: fileIo.map(([row]) => JSON.parse(row)),
    }
  }
}

function resourceSampler(processId) {
  assert.ok(Number.isSafeInteger(processId) && processId > 0, 'CAP_APP_PID 必须是应用进程 ID')
  const processSnapshot = `
    $ErrorActionPreference = 'Stop'
    $app = Get-Process -Id ${processId}
    $states = @{}
    foreach ($thread in $app.Threads) {
      $state = [string]$thread.ThreadState
      $states[$state] = 1 + [int]$states[$state]
    }
    @{
      pid = $app.Id
      cpuSeconds = $app.TotalProcessorTime.TotalSeconds
      workingSetBytes = $app.WorkingSet64
      privateBytes = $app.PrivateMemorySize64
      threads = $app.Threads.Count
      threadStates = $states
    } | ConvertTo-Json -Compress
  `
  let prior
  return async () => {
    const hostCpus = cpus()
    const cpu = hostCpus.reduce((times, { times: current }) => ({
      totalMs: times.totalMs + Object.values(current).reduce((sum, value) => sum + value, 0),
      idleMs: times.idleMs + current.idle,
    }), { totalMs: 0, idleMs: 0 })
    const totalDelta = prior && cpu.totalMs - prior.totalMs
    const hostCpuBusyRatio = totalDelta > 0 ? 1 - (cpu.idleMs - prior.idleMs) / totalDelta : null
    prior = cpu
    const host = { logicalCpus: hostCpus.length, cpuBusyRatio: hostCpuBusyRatio,
      cpuTotalMs: cpu.totalMs, cpuIdleMs: cpu.idleMs, freeMemoryBytes: freemem(), totalMemoryBytes: totalmem() }
    const application = await execute('pwsh.exe', ['-NoProfile', '-NonInteractive', '-Command', processSnapshot],
      { timeout: 4000, windowsHide: true }).then(({ stdout }) => JSON.parse(stdout))
      .catch(error => ({ error: error.killed ? '进程资源采样超时' : (error.stderr?.trim() || error.code || '进程资源采样失败') }))
    return { host, application }
  }
}

async function acquireTimer(base, password) {
  const headers = password ? { Authorization: 'Basic ' + Buffer.from('admin:' + password).toString('base64') } : {}
  const response = await fetch(new URL('/actuator/metrics/hikaricp.connections.acquire', base),
    { headers, redirect: 'error', signal: AbortSignal.timeout(1500) })
  if (!response.ok) {
    await response.body?.cancel()
    return { error: 'HTTP ' + response.status }
  }
  const { baseUnit, measurements } = await response.json()
  return { baseUnit, measurements: Object.fromEntries(measurements.map(({ statistic, value }) => [statistic, value])) }
}

export async function startCapacityDiagnostics({ base, db, output }, sql, options = {}) {
  const processId = options.processId ?? Number(process.env.CAP_APP_PID)
  const lockMs = options.lockMs ?? Number(process.env.CAP_DIAGNOSTIC_LOCK_MS ?? 1000)
  const resourceMs = options.resourceMs ?? Number(process.env.CAP_DIAGNOSTIC_RESOURCE_MS ?? 5000)
  assert.match(base, /^http:\/\/127\.0\.0\.1:\d+$/)
  assert.ok([lockMs, resourceMs].every(ms => Number.isSafeInteger(ms) && ms >= 250 && ms <= 60_000),
    '诊断采样周期必须在 250 至 60000 毫秒之间')
  const sampleMysql = mysqlSampler(db, sql)
  const sampleResources = resourceSampler(processId)
  await mkdir(output, { recursive: true })
  const stopLocks = sampler(join(output, 'diagnostic-locks.jsonl'), lockMs, async () => {
    const [mysql, hikariAcquire] = await Promise.all([
      sampleMysql().catch(error => ({ error: error.message })),
      acquireTimer(base, process.env.CAP_ADMIN_PASSWORD).catch(error => ({ error: error.message })),
    ])
    return { mysql, hikariAcquire }
  })
  const stopResources = sampler(join(output, 'diagnostic-resources.jsonl'), resourceMs, sampleResources)
  return async () => { await Promise.all([stopLocks(), stopResources()]) }
}
