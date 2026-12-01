import { readFile } from 'node:fs/promises'
import { join } from 'node:path'

const dir = process.argv[2]
if (!dir || process.argv.length !== 3) throw new Error('用法：node scripts/capacity-webhook-timeline.mjs <运行目录>')

async function read(name, required = false) {
  try {
    return (await readFile(join(dir, name), 'utf8')).replace(/^\ufeff/, '')
  } catch (error) {
    if (required || error.code !== 'ENOENT') throw error
    return ''
  }
}

const millis = (end, start) => Number(BigInt(end) - BigInt(start)) / 1e9
const last = values => values.at(-1)
const jsonLines = value => value.split(/\r?\n/).filter(Boolean).map(JSON.parse)

function distributions(values) {
  if (!values.length) return { count: 0 }
  const sorted = values.toSorted((a, b) => a - b)
  const pick = percentile => sorted[Math.ceil(sorted.length * percentile) - 1]
  return { count: values.length, p50: pick(.5), p95: pick(.95), p99: pick(.99), max: last(sorted) }
}

const [applicationLog, sqlLog, diagnosticLog, webhookRun] = await Promise.all([
  read('app.stdout.log', true),
  read('statements.tsv', true),
  read('diagnostic-locks.jsonl'),
  read('r100.json')
])
const measurement = webhookRun ? JSON.parse(webhookRun) : null
const workload = new Map((measurement?.requests ?? []).map(request => [request.requestId, request]))

const appByRequest = new Map()
for (const [, id, stage, epochMs, durationNs, connection, status] of applicationLog.matchAll(
  /\bCAP_WEBHOOK ([A-Za-z0-9._-]+) (\w+) (\d+) (\d+) (-?\d+) (-?\d+)/g
)) {
  const stages = appByRequest.get(id) ?? []
  stages.push({ stage, epochMs: Number(epochMs), ms: Number(durationNs) / 1e6, connection: Number(connection), status: Number(status) })
  appByRequest.set(id, stages)
}

const sourceQuery = /^SELECT \* FROM alert_source WHERE code=.* FOR UPDATE$/i
const transactions = new Map()
const pendingLocks = new Map()
for (const line of sqlLog.trimEnd().split(/\r?\n/).slice(1)) {
  const [threadId, eventId, transactionEventId, startPs, endPs, durationPs, error, sql, digest] = line.split('\t')
  if (!/^\d+$/.test(startPs) || !/^\d+$/.test(endPs)) continue
  const row = { eventId, startPs, endPs, ms: Number(durationPs) / 1e9, error: Number(error), sql, digest }
  if (transactionEventId === 'NULL') {
    if (sourceQuery.test(sql) && row.error === 0) pendingLocks.set(threadId, row)
    else pendingLocks.delete(threadId)
    continue
  }
  const key = threadId + '/' + transactionEventId
  const group = transactions.get(key) ?? []
  const pending = pendingLocks.get(threadId)
  // InnoDB can start the transaction inside the first locking read.
  if (pending && BigInt(transactionEventId) > BigInt(pending.eventId)) group.push(pending)
  pendingLocks.delete(threadId)
  group.push(row)
  transactions.set(key, group)
}

const sampledHolders = new Map()
const unresolvedHolders = []
for (const sample of jsonLines(diagnosticLog)) {
  const waits = sample.mysql?.lockWaits ?? []
  const alertWaits = waits.filter(wait => wait.table === 'alert_source')
  const waitingTransactions = new Set(waits.map(wait => wait.requestingTransactionId))
  for (const wait of alertWaits) {
    if (waitingTransactions.has(wait.blockingTransactionId)) continue
    const observed = { sampledAt: sample.sampledAt, ...wait }
    const tx = wait.blockingTransactionEventId ?? wait.blockingCompletedStatement?.transactionEventId
    if (tx && wait.blockingThreadId) {
      const key = wait.blockingThreadId + '/' + tx
      const samples = sampledHolders.get(key) ?? []
      samples.push(observed)
      sampledHolders.set(key, samples)
    } else {
      unresolvedHolders.push(observed)
    }
  }
}


const deliveryInsert = /^INSERT INTO alert_delivery\([^)]*\) VALUES\('[-\w]+','[-\w]+','[-\w]+','([A-Za-z0-9._-]+)'/i
const results = []
for (const [key, statements] of transactions) {
  const sourceLock = statements.find(row => sourceQuery.test(row.sql))
  const samples = sampledHolders.get(key) ?? []
  if (!sourceLock && !samples.length) continue
  const [threadId, transactionEventId] = key.split('/')
  const requestId = statements.map(row => row.sql?.match(deliveryInsert)?.[1]).find(Boolean) ?? null
  const appStages = appByRequest.get(requestId) ?? []
  const appStatus = last(appStages.filter(stage => stage.stage === 'response'))?.status ?? null
  const connection = appStages.find(stage => stage.connection > 0)?.connection
    ?? samples.find(sample => sample.blockingConnectionId)?.blockingConnectionId ?? null
  const index = sourceLock ? statements.indexOf(sourceLock) : -1
  const afterLock = index >= 0 ? statements.slice(index + 1) : []
  const commit = afterLock.find(row => /^COMMIT$/i.test(row.sql))
  const ends = commit ? afterLock.slice(0, afterLock.indexOf(commit) + 1) : afterLock
  let previousEnd = sourceLock?.endPs ?? null
  const timeline = ends.map(row => {
    const precedingGapMs = millis(row.startPs, previousEnd)
    previousEnd = row.endPs
    return { eventId: row.eventId, digest: row.digest === 'NULL' ? null : row.digest,
      sqlMs: row.ms, precedingGapMs, elapsedSinceLockMs: millis(row.endPs, sourceLock.endPs), error: row.error }
  })
  results.push({ requestId, client: workload.get(requestId) ?? null, appStatus, connection, threadId,
    transactionEventId, appStages, blockingSamples: samples, sourceLockSqlMs: sourceLock?.ms ?? null,
    postLockAndCommitMs: commit ? millis(commit.endPs, sourceLock.endPs) : null,
    postLockSqlMs: timeline.filter(row => row.eventId !== commit?.eventId).reduce((sum, row) => sum + row.sqlMs, 0),
    betweenSqlMs: timeline.reduce((sum, row) => sum + row.precedingGapMs, 0),
    commitSqlMs: commit?.ms ?? null, timeline })
  if (samples.length) sampledHolders.delete(key)
}

const measured = results.filter(row => workload.has(row.requestId))
const holders = results.filter(row => row.blockingSamples.length)
const summarize = rows => Object.fromEntries([
  'sourceLockSqlMs', 'postLockAndCommitMs', 'postLockSqlMs', 'betweenSqlMs', 'commitSqlMs'
].map(field => [field, distributions(rows.flatMap(row => row[field] == null ? [] : [row[field]]))]))
const phases = Object.fromEntries([...new Set(measured.flatMap(row => row.appStages.map(stage => stage.stage)))]
  .map(stage => [stage, distributions(measured.flatMap(row => row.appStages.filter(mark => mark.stage === stage).map(mark => mark.ms)))]))
console.log(JSON.stringify({
  methodology: {
    requestJoin: '按 alert_delivery.request_id 与应用阶段日志连接，并根据线程及事务 EVENT_ID 归组。',
    sourceLock: 'MySQL 语句耗时覆盖行锁等待与 SELECT 执行。',
    postLock: '从首次源锁 SQL 结束至 COMMIT SQL 结束的代理，包含 SQL、语句间空档与服务器提交。空档也包含网络、JDBC 和日志开销。',
    commit: 'before_commit 至 after_commit 为应用回调边界。MySQL 计时器值不直接等于 JVM 墙钟。',
    borrow: 'tx_entry 包含 Filter 之后的请求处理、池借用和事务初始化。池借用时间应同时参考 Hikari acquire。',
    coverage: '无持久化投递或历史语句已被覆盖的事务可能无法关联请求。'
  },
  summary: { measurementRequests: workload.size, matchingSqlTransactions: measured.length,
    appRequests: appByRequest.size, sampledRootHolders: holders.length,
    measured: summarize(measured), holders: summarize(holders), phases },
  unresolvedHolders: [...unresolvedHolders, ...[...sampledHolders.values()].flat()],
  transactions: results
}, null, 2))

