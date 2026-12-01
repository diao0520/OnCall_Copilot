import { createReadStream } from 'node:fs'
import { readFile } from 'node:fs/promises'
import { createInterface } from 'node:readline'
import { Readable } from 'node:stream'
import { pipeline } from 'node:stream/promises'
import { parseArgs } from 'node:util'

const stages = ['claim', 'broker', 'consume', 'lock', 'processed', 'commit']
const segments = {
  receiveToClaim: ['received', 'claim'],
  claimToBroker: ['claim', 'broker'],
  brokerToConsume: ['broker', 'consume'],
  consumeToCommit: ['consume', 'commit'],
}
const marker = /\bCAP_STAGE(?=[\s,]|$)/
const usage = [
  '用法  node scripts/capacity-aggregate-stages.mjs [--format json|ndjson] --log app.stdout.log r100.json [r250.json ...]',
  '也可把日志路径作为第一个位置参数。结果写入标准输出，默认使用 JSON。',
  '四段依次为接收至认领、认领至 Broker、Broker 至消费、消费至提交。',
  '每个阶段取时间最早的一条记录作为四段边界，同毫秒按日志顺序取首条。',
  '分位数使用最近秩。阶段耗时统计使用日志中的 durationNanos，每秒速率统计使用匹配到的全部日志记录。',
  '每秒速率按 Unix 时间整秒分桶，仅输出有阶段记录的秒。',
  'NDJSON 每行一个对象，type 为 log、summary、event 或 second。',
].join('\n')

function unsignedInteger(value) {
  if (typeof value === 'string' && /^\d+$/.test(value)) value = Number(value)
  return Number.isSafeInteger(value) && value >= 0 ? value : null
}

function eventId(value) {
  if (typeof value === 'string') return value.trim() || null
  return unsignedInteger(value) === null ? null : String(value)
}

async function readRun(file) {
  const source = await readFile(file, 'utf8')
  let run
  try {
    run = JSON.parse(source.replace(/^\uFEFF/, ''))
  } catch (error) {
    throw new Error(file + ' 的 JSON 无法解析（' + error.message + '）')
  }
  if (!Array.isArray(run?.events)) throw new Error(file + ' 缺少 events 数组')
  const columns = Array.isArray(run.eventColumns) ? run.eventColumns : []
  const events = run.events.map((row, index) => {
    if (row === null || typeof row !== 'object') {
      throw new Error(file + ' 的 events[' + index + '] 必须是数组或对象')
    }
    const fields = Array.isArray(row)
      ? Object.fromEntries(columns.map((column, columnIndex) => [column, row[columnIndex]]))
      : row
    return {
      sourceEventId: fields.sourceEventId ?? null,
      eventId: fields.eventId ?? null,
      outboxEventId: eventId(fields.outboxEventId),
      receivedEpochMs: unsignedInteger(fields.receivedEpochMs),
      raw: row,
    }
  })
  return { file, requestedRps: run.summary?.requestedRps ?? null, eventColumns: columns, events }
}

async function readStageLog(file, recordsById) {
  const summary = { file, matched: 0, unmatched: 0, malformed: 0 }
  const input = createReadStream(file, { encoding: 'utf8' })
  const lines = createInterface({ input, crlfDelay: Infinity })
  let lineNumber = 0
  for await (const line of lines) {
    lineNumber++
    const match = marker.exec(line)
    if (!match) continue
    const payload = line.slice(match.index + match[0].length).trim().replace(/^,\s*/, '')
    const fields = payload.includes(',') ? payload.split(',').map(value => value.trim()) : payload.split(/\s+/)
    const [id, stage, epoch, duration] = fields
    const epochMillis = unsignedInteger(epoch)
    const durationNanos = unsignedInteger(duration)
    if (fields.length !== 4 || !id || /\s/.test(id) || !stages.includes(stage) ||
        epochMillis === null || durationNanos === null) {
      summary.malformed++
      continue
    }
    const records = recordsById.get(id)
    if (records) {
      records.push({ stage, epochMillis, durationNanos, lineNumber })
      summary.matched++
    } else {
      summary.unmatched++
    }
  }
  return summary
}

function byStage(makeValue) {
  return Object.fromEntries(stages.map(stage => [stage, makeValue()]))
}

function distributionMs(values) {
  values.sort((a, b) => a - b)
  const count = values.length
  const percentile = rank => count ? values[Math.ceil(rank * count) - 1] : null
  return { count, p50: percentile(0.5), p95: percentile(0.95), p99: percentile(0.99) }
}

function correlate(event, records) {
  const stageRecords = byStage(() => [])
  for (const record of records) stageRecords[record.stage].push(record)
  const timestamps = { received: event.receivedEpochMs }
  for (const stage of stages) {
    stageRecords[stage].sort((a, b) => a.epochMillis - b.epochMillis || a.lineNumber - b.lineNumber)
    timestamps[stage] = stageRecords[stage][0]?.epochMillis ?? null
  }
  const spans = {}
  for (const [name, [start, end]] of Object.entries(segments)) {
    const missing = [start, end].filter(stage => timestamps[stage] === null)
    const elapsed = timestamps[end] - timestamps[start]
    spans[name] = {
      durationMs: missing.length === 0 && elapsed >= 0 ? elapsed : null,
      missing,
      reversed: missing.length === 0 && elapsed < 0,
    }
  }
  return { ...event, stages: stageRecords, segments: spans }
}

function aggregateRun(run, recordsById) {
  const events = run.events.map(event => correlate(event, recordsById.get(event.outboxEventId) ?? []))
  const total = events.length
  const stageStats = {}
  const segmentStats = {}
  const rates = new Map()
  const coverage = {
    events: total,
    missingOutboxEventId: events.filter(event => event.outboxEventId === null).length,
    missingReceivedEpochMs: events.filter(event => event.receivedEpochMs === null).length,
    withStageRecords: events.filter(event => stages.some(stage => event.stages[stage].length)).length,
    withAllFourSegments: events.filter(event =>
      Object.values(event.segments).every(span => span.durationMs !== null)).length,
  }
  const durationsByStage = byStage(() => [])
  for (const id of new Set(events.map(event => event.outboxEventId))) {
    for (const { stage, epochMillis, durationNanos } of recordsById.get(id) ?? []) {
      durationsByStage[stage].push(durationNanos / 1e6)
      const second = Math.floor(epochMillis / 1000)
      if (!rates.has(second)) rates.set(second, byStage(() => 0))
      rates.get(second)[stage]++
    }
  }
  for (const stage of stages) {
    const covered = events.filter(event => event.stages[stage].length > 0).length
    stageStats[stage] = {
      covered,
      missing: total - covered,
      durationMs: distributionMs(durationsByStage[stage]),
    }
  }
  for (const name of Object.keys(segments)) {
    const durations = []
    let missing = 0
    let reversed = 0
    for (const event of events) {
      const span = event.segments[name]
      if (span.missing.length) missing++
      if (span.reversed) reversed++
      if (span.durationMs !== null) durations.push(span.durationMs)
    }
    segmentStats[name] = { covered: durations.length, missing, reversed, durationMs: distributionMs(durations) }
  }
  const perSecond = [...rates].sort(([left], [right]) => left - right)
    .map(([epochSecond, counts]) => ({ epochSecond, counts }))
  return {
    file: run.file,
    requestedRps: run.requestedRps,
    eventColumns: run.eventColumns,
    summary: { coverage, stages: stageStats, segments: segmentStats },
    events,
    perSecond,
  }
}

function* ndjson(log, runs) {
  const line = record => JSON.stringify(record) + '\n'
  yield line({ type: 'log', ...log })
  for (const { file, requestedRps, eventColumns, summary, events, perSecond } of runs) {
    yield line({ type: 'summary', file, requestedRps, eventColumns, ...summary })
    for (const event of events) yield line({ type: 'event', file, ...event })
    for (const second of perSecond) yield line({ type: 'second', file, ...second })
  }
}

async function main() {
  const { values, positionals } = parseArgs({
    allowPositionals: true,
    options: {
      log: { type: 'string' },
      format: { type: 'string', default: 'json' },
      help: { type: 'boolean', short: 'h' },
    },
  })
  if (values.help) {
    console.log(usage)
    return
  }
  const logFile = values.log ?? positionals.shift()
  if (!logFile || !positionals.length || !['json', 'ndjson'].includes(values.format)) {
    throw new Error(usage)
  }

  const runs = await Promise.all(positionals.map(readRun))
  const recordsById = new Map()
  for (const run of runs) {
    for (const { outboxEventId } of run.events) {
      if (outboxEventId !== null && !recordsById.has(outboxEventId)) recordsById.set(outboxEventId, [])
    }
  }
  const log = await readStageLog(logFile, recordsById)
  const results = runs.map(run => aggregateRun(run, recordsById))
  const output = values.format === 'ndjson'
    ? Readable.from(ndjson(log, results))
    : Readable.from([JSON.stringify({ log, runs: results }, null, 2) + '\n'])
  await pipeline(output, process.stdout)
}

try {
  await main()
} catch (error) {
  console.error('容量分段聚合失败：' + error.message)
  process.exitCode = 1
}
