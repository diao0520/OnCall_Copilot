import { createReadStream } from 'node:fs'
import { readFile } from 'node:fs/promises'
import { join } from 'node:path'
import { createInterface } from 'node:readline'
import { parseArgs } from 'node:util'

const batchLimit = 100
const backlogFields = ['ready', 'oldestMs', 'retry', 'leased']
const roundCounters = ['selected', 'claimed', 'confirmed', 'written']
const coreStages = ['received', 'claim', 'broker', 'outbox_write', 'consume', 'lock', 'processed', 'commit']
const segments = {
  receiveToClaim: ['received', 'claim'],
  claimToBroker: ['claim', 'broker'],
  brokerToOutboxWrite: ['broker', 'outbox_write'],
  brokerToConsume: ['broker', 'consume'],
  consumeToLock: ['consume', 'lock'],
  lockToCommit: ['lock', 'commit'],
  consumeToCommit: ['consume', 'commit'],
  receiveToCommit: ['received', 'commit'],
}
const usage = '用法  node scripts/capacity-outbox-summary.mjs <第六轮 run 目录>'

function integer(value) {
  if (typeof value === 'string' && /^-?\d+$/.test(value)) value = Number(value)
  return Number.isSafeInteger(value) ? value : null
}

function nonnegative(value) {
  return value !== null && value >= 0
}

function distribution(values) {
  const ordered = [...values].sort((a, b) => a - b)
  const count = ordered.length
  const sum = values.reduce((total, value) => total + value, 0)
  return {
    count,
    sum,
    mean: count ? sum / count : null,
    p50: ordered[Math.ceil(count * 0.5) - 1] ?? null,
    p95: ordered[Math.ceil(count * 0.95) - 1] ?? null,
    max: ordered.at(-1) ?? null,
  }
}

function parseBacklog(field) {
  const values = field.split(',').map(integer)
  if (values.length !== backlogFields.length ||
      !values.every(value => nonnegative(value) || value === -1)) return undefined
  if (values.includes(-1)) return values.every(value => value === -1) ? null : undefined
  return Object.fromEntries(backlogFields.map((name, index) => [name, values[index]]))
}

function parseRound(fields) {
  if (fields.length !== 10) return null
  const [startEpoch, endEpoch, gapNanos, queryNanos, ...counts] = fields.slice(0, 8).map(integer)
  const before = parseBacklog(fields[8])
  const after = parseBacklog(fields[9])
  if (![startEpoch, endEpoch, queryNanos, ...counts].every(nonnegative) ||
      endEpoch < startEpoch || !(nonnegative(gapNanos) || gapNanos === -1) ||
      before === undefined || after === undefined) return null
  const [selected, claimed, confirmed, written] = counts
  return { startEpoch, endEpoch, gapNanos, queryNanos, selected, claimed, confirmed, written, before, after }
}

async function readRun(directory) {
  const file = join(directory, 'r100.json')
  const run = JSON.parse((await readFile(file, 'utf8')).replace(/^\uFEFF/, ''))
  const durationMs = run?.summary?.durationMs
  if (!Array.isArray(run?.events) || !Number.isFinite(durationMs) || durationMs <= 0) {
    throw new Error('r100.json 缺少 events 或有效的 summary.durationMs')
  }

  const events = run.events.map(row => {
    const fields = Array.isArray(row) && Array.isArray(run.eventColumns)
      ? Object.fromEntries(run.eventColumns.map((column, index) => [column, row[index]]))
      : row
    const rawId = fields?.outboxEventId
    const id = typeof rawId === 'string' ? rawId.trim() : String(integer(rawId) ?? '')
    return {
      id: id && id !== '-' ? id : null,
      receivedEpochMs: integer(fields?.receivedEpochMs),
    }
  })

  const received = events.map(event => event.receivedEpochMs).filter(nonnegative)
  if (!received.length) throw new Error('r100.json 缺少有效的事件接收时间，无法估算测量窗口')
  const startEpochMs = received.reduce((earliest, epoch) => Math.min(earliest, epoch))
  return { events, startEpochMs, endEpochMs: startEpochMs + durationMs }
}

async function readLog(file, eventIds) {
  const rounds = []
  const stages = new Map()
  const log = { malformedRounds: 0, malformedStages: 0, matchedStages: 0, unmatchedStages: 0 }
  const input = createReadStream(file, { encoding: 'utf8' })
  const lines = createInterface({ input, crlfDelay: Infinity })
  for await (const line of lines) {
    const marker = /\b(CAP_OUTBOX_ROUND|CAP_STAGE)(?=\s|$)/.exec(line)
    if (!marker) continue
    const fields = line.slice(marker.index + marker[0].length).trim().split(/\s+/)
    if (marker[1] === 'CAP_OUTBOX_ROUND') {
      const round = parseRound(fields)
      if (round) rounds.push(round)
      else log.malformedRounds++
      continue
    }

    const [id, stage, epoch, duration] = fields
    const epochMs = integer(epoch)
    const durationNanos = integer(duration)
    if (fields.length !== 4 || !/^[a-z][a-z0-9_]*$/.test(stage) ||
        stage === 'received' || !nonnegative(epochMs) || !nonnegative(durationNanos)) {
      log.malformedStages++
    } else if (eventIds.has(id)) {
      if (!stages.has(stage)) stages.set(stage, [])
      stages.get(stage).push({ id, epochMs, durationMs: durationNanos / 1e6 })
      log.matchedStages++
    } else {
      log.unmatchedStages++
    }
  }
  rounds.sort((a, b) => a.startEpoch - b.startEpoch)
  return { rounds, stages, log }
}

function summarizeRounds(rounds) {
  const fullRounds = rounds.filter(round => round.selected === batchLimit).length
  const totals = Object.fromEntries(roundCounters.map(field => [
    field, rounds.reduce((sum, round) => sum + round[field], 0),
  ]))
  const wallMs = distribution(rounds.map(round => round.endEpoch - round.startEpoch))
  const queryMs = distribution(rounds.map(round => round.queryNanos / 1e6))
  const backlog = Object.fromEntries(['before', 'after'].map(side => {
    const samples = rounds.map(round => round[side]).filter(sample => sample !== null)
    return [side, {
      missing: rounds.length - samples.length,
      ...Object.fromEntries(backlogFields.map(field => [
        field, distribution(samples.map(sample => sample[field])),
      ])),
    }]
  }))
  return {
    rounds: rounds.length,
    gapMs: distribution(rounds.filter(round => round.gapNanos >= 0).map(round => round.gapNanos / 1e6)),
    fullRounds,
    fullRatio: rounds.length ? fullRounds / rounds.length : null,
    totals,
    wallMs,
    queryMs,
    wallMsPerWritten: totals.written ? wallMs.sum / totals.written : null,
    queryMsPerSelected: totals.selected ? queryMs.sum / totals.selected : null,
    backlog,
  }
}

function summarizeStages(events, stages, { startEpochMs, endEpochMs }) {
  const received = events.filter(event => nonnegative(event.receivedEpochMs))
  const stageNames = [...new Set([...coreStages, ...stages.keys()])]
  const firstByStage = new Map()
  const rates = new Map()
  const addToSecond = (stage, epochMs) => {
    const second = Math.floor(epochMs / 1000)
    if (!rates.has(second)) rates.set(second, new Map())
    const counts = rates.get(second)
    counts.set(stage, (counts.get(stage) ?? 0) + 1)
  }
  for (const event of received) addToSecond('received', event.receivedEpochMs)

  const stageStats = Object.fromEntries(stageNames.slice(1).map(stage => {
    const records = stages.get(stage) ?? []
    const firstById = new Map()
    let windowRecords = 0
    for (const { id, epochMs } of records) {
      firstById.set(id, Math.min(firstById.get(id) ?? epochMs, epochMs))
      if (startEpochMs <= epochMs && epochMs < endEpochMs) windowRecords++
      addToSecond(stage, epochMs)
    }
    firstByStage.set(stage, firstById)
    return [stage, {
      matchedEvents: firstById.size,
      windowRecords,
      windowRatePerSecond: windowRecords * 1000 / (endEpochMs - startEpochMs),
      durationMs: distribution(records.map(record => record.durationMs)),
    }]
  }))

  const segmentStats = Object.fromEntries(Object.entries(segments).map(([name, [from, to]]) => {
    const durations = []
    let missing = 0
    let reversed = 0
    for (const { id, receivedEpochMs } of events) {
      const start = from === 'received' ? receivedEpochMs : firstByStage.get(from).get(id) ?? null
      const end = firstByStage.get(to).get(id) ?? null
      if (!nonnegative(start) || !nonnegative(end)) missing++
      else if (end < start) reversed++
      else durations.push(end - start)
    }
    return [name, { missing, reversed, durationMs: distribution(durations) }]
  }))

  const perSecond = [...rates].sort(([left], [right]) => left - right)
    .map(([epochSecond, counts]) => ({
      epochSecond,
      counts: Object.fromEntries(stageNames.map(stage => [stage, counts.get(stage) ?? 0])),
    }))
  return {
    events: events.length,
    missingOutboxEventId: events.filter(event => event.id === null).length,
    missingReceivedEpochMs: events.length - received.length,
    stages: stageStats,
    segments: segmentStats,
    perSecond,
  }
}

async function main() {
  const { values, positionals } = parseArgs({
    allowPositionals: true,
    options: { help: { type: 'boolean', short: 'h' } },
  })
  if (values.help) {
    console.log(usage)
    return
  }
  if (positionals.length !== 1) throw new Error(usage)

  const [directory] = positionals
  const { events, startEpochMs, endEpochMs } = await readRun(directory)
  const eventIds = new Set(events.map(event => event.id).filter(id => id !== null))
  const { rounds, stages, log } = await readLog(join(directory, 'app.stdout.log'), eventIds)
  const inWindow = round => startEpochMs <= round.startEpoch && round.startEpoch < endEpochMs
  const windowRounds = rounds.filter(inWindow)
  const readyAfter = round => (round.after?.ready ?? 0) > 0
  const nextGaps = rounds.slice(1).flatMap((round, index) => {
    const previous = rounds[index]
    return inWindow(previous) && readyAfter(previous) && round.gapNanos >= 0
      ? [round.gapNanos / 1e6]
      : []
  })
  const window = { startEpochMs, endEpochMs, durationMs: endEpochMs - startEpochMs }
  console.log(JSON.stringify({
    window,
    notes: {
      window: '用首个实测事件接收时间加实测发送时长估算左闭右开窗口，按轮次开始时间归入窗口。',
      rounds: '轮次按日志全局计数。取满指 selected 等于第六轮批上限 100，轮末积压指 after.ready 大于零。',
      gaps: 'gapMs 是进入当轮前的等待，nextGapMsAfterBacklog 是有积压轮结束后的下一次等待，可跨窗口右边界。首轮 -1 不计入。',
      stages: '按 outboxEventId 匹配实测事件，涵盖排空期。分段取各阶段最早时间戳，缺失或倒序单列。阶段耗时取 durationNanos。',
      perSecond: '按 Unix 秒统计阶段记录次数，含窗口和排空期。无记录的秒省略，边界秒使用原始计数。',
    },
    batchLimit,
    log: { ...log, validRounds: rounds.length },
    rounds: {
      window: summarizeRounds(windowRounds),
      readyAfter: summarizeRounds(windowRounds.filter(readyAfter)),
      nextGapMsAfterBacklog: distribution(nextGaps),
    },
    ...summarizeStages(events, stages, window),
  }, null, 2))
}

try {
  await main()
} catch (error) {
  console.error('第六轮 Outbox 汇总失败。' + error.message)
  process.exitCode = 1
}
