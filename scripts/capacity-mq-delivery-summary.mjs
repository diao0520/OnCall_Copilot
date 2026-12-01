import { open, readFile } from 'node:fs/promises'
import { join } from 'node:path'

const defaultRun = '.local/capacity-r7'
const usage = '用法  node scripts/capacity-mq-delivery-summary.mjs [第七轮目录或具体运行目录]'
const marker = /\b(CAP_MQ_ACK|CAP_MQ_DELIVERY|CAP_STAGE)(?=[\s,]|$)/
const wallSegments = {
  receivedToClaimMs: ['received', 'claim'],
  claimToBrokerMs: ['claim', 'broker'],
  brokerToConsumeMs: ['broker', 'consume'],
  consumeToCommitMs: ['consume', 'commit'],
}
const mqSegments = [
  'ackToPullMs', 'ackToPullNs', 'pullToListenerNs',
  'listenerToBusinessProxyNs', 'ackToBusinessProxyNs',
]

function integer(value, minimum = 0) {
  if (typeof value === 'string' && /^-?\d+$/.test(value)) value = Number(value)
  return Number.isSafeInteger(value) && value >= minimum ? value : null
}

function normalizeId(value) {
  if (typeof value === 'string') return value.trim() || null
  return integer(value) === null ? null : String(value)
}

async function readRun(path) {
  const run = JSON.parse((await readFile(path, 'utf8')).replace(/^\uFEFF/, ''))
  if (!Array.isArray(run?.events)) throw new Error('r100.json 缺少 events 数组')
  return run.events.map((row, index) => {
    if (!row || typeof row !== 'object') throw new Error('无效事件行 ' + (index + 1))
    if (Array.isArray(row) &&
        (!Array.isArray(run.eventColumns) || !run.eventColumns.includes('outboxEventId'))) {
      throw new Error('r100.json 的 eventColumns 缺少 outboxEventId')
    }
    const fields = Array.isArray(row)
      ? Object.fromEntries(run.eventColumns.map((column, i) => [column, row[i]]))
      : row
    return {
      rowNumber: index + 1,
      sourceEventId: fields.sourceEventId ?? null,
      eventId: fields.eventId ?? null,
      outboxEventId: normalizeId(fields.outboxEventId),
      receivedEpochMs: integer(fields.receivedEpochMs),
    }
  })
}

function parseRecord(type, fields, lineNumber) {
  if (type === 'CAP_STAGE') {
    const [stage, epoch, duration] = fields
    const epochMs = integer(epoch)
    if (fields.length !== 3 || !/^[\w-]+$/.test(stage ?? '') ||
        epochMs === null || !/^\d+$/.test(duration)) return null
    return { stage, epochMs, durationNs: BigInt(duration), lineNumber }
  }

  const isAck = type === 'CAP_MQ_ACK'
  const [topic, broker, queueText, offset, ...timing] = fields
  const queue = integer(queueText, -1)
  if (fields.length !== (isAck ? 6 : 9) || !topic || !broker ||
      queue === null || !/^-?\d+$/.test(offset) ||
      !timing.every(value => /^-?\d+$/.test(value))) return null
  const key = { topic, broker, queue, offset: BigInt(offset).toString() }
  if (isAck) {
    const [epoch, nano] = timing
    const epochMs = integer(epoch)
    return epochMs === null ? null : { key, epochMs, nano, lineNumber }
  }
  const [retryText, epoch, pullNano, listenerNano, businessProxyNano] = timing
  const retry = integer(retryText)
  const pullEpochMs = integer(epoch, -1)
  if (retry === null || pullEpochMs === null) return null
  return { key, retry, pullEpochMs, pullNano, listenerNano, businessProxyNano, lineNumber }
}

async function readLog(path, byEventId) {
  const types = ['CAP_MQ_ACK', 'CAP_MQ_DELIVERY', 'CAP_STAGE']
  const counts = Object.fromEntries(types.map(type => [type, { matched: 0, unmatched: 0, malformed: 0 }]))
  const rates = new Map()
  const file = await open(path)
  let lineNumber = 0
  try {
    for await (const line of file.readLines({ autoClose: false })) {
      lineNumber++
      const match = marker.exec(line)
      if (!match) continue
      const [type] = match
      const payload = line.slice(match.index + type.length).trim().replace(/^,\s*/, '')
      const [id, ...fields] = payload.includes(',')
        ? payload.split(',').map(value => value.trim())
        : payload.split(/\s+/)
      const record = id && !/\s/.test(id) ? parseRecord(type, fields, lineNumber) : null
      const count = counts[type]
      if (!record) {
        count.malformed++
        continue
      }
      const event = byEventId.get(id)
      if (!event) {
        count.unmatched++
        continue
      }
      count.matched++
      if (type === 'CAP_STAGE') {
        event.stages.push(record)
      } else {
        const { key, ...sample } = record
        const queueKey = JSON.stringify(key)
        if (!event.queues.has(queueKey)) event.queues.set(queueKey, { ...key, acks: [], deliveries: [] })
        const queue = event.queues.get(queueKey)
        const records = type === 'CAP_MQ_ACK' ? queue.acks : queue.deliveries
        records.push(sample)
      }
      const epochMs = record.epochMs ?? record.pullEpochMs
      if (epochMs >= 0) {
        const second = Math.floor(epochMs / 1000)
        if (!rates.has(second)) rates.set(second, { ack: 0, pull: 0, stages: new Map() })
        const bucket = rates.get(second)
        if (type === 'CAP_MQ_ACK') bucket.ack++
        if (type === 'CAP_MQ_DELIVERY') bucket.pull++
        if (type === 'CAP_STAGE') bucket.stages.set(record.stage, (bucket.stages.get(record.stage) ?? 0) + 1)
      }
    }
  } finally {
    await file.close()
  }
  const perSecond = [...rates].sort(([a], [b]) => a - b).map(([epochSecond, bucket]) => ({
    epochSecond, ack: bucket.ack, pull: bucket.pull, stages: Object.fromEntries(bucket.stages),
  }))
  return { counts, perSecond }
}

function distribution(values, missing) {
  values.sort((a, b) => a < b ? -1 : a > b ? 1 : 0)
  const count = values.length
  const percentile = rank => count ? values[Math.ceil(count * rank) - 1] : null
  return {
    count, missing, negative: values.filter(value => value < 0).length,
    p50: percentile(0.50), p95: percentile(0.95), p99: percentile(0.99),
  }
}

function nanoDelta(start, end) {
  return start == null || end == null ? null : BigInt(end) - BigInt(start)
}

function pairQueue(queue) {
  const { acks } = queue
  const ack = acks[0]
  const deliveries = queue.deliveries.map(delivery => {
    const { pullEpochMs, pullNano, listenerNano, businessProxyNano } = delivery
    const hasPull = pullEpochMs !== -1
    return {
      ...delivery,
      ackLineNumber: ack?.lineNumber ?? null,
      missingAck: !ack,
      missingPull: !hasPull,
      segments: {
        ackToPullMs: ack && hasPull ? pullEpochMs - ack.epochMs : null,
        ackToPullNs: nanoDelta(ack?.nano, hasPull ? pullNano : null),
        pullToListenerNs: nanoDelta(hasPull ? pullNano : null, listenerNano),
        listenerToBusinessProxyNs: nanoDelta(listenerNano, businessProxyNano),
        ackToBusinessProxyNs: nanoDelta(ack?.nano, businessProxyNano),
      },
    }
  })
  return {
    ...queue, deliveries,
    missingAck: acks.length === 0, missingDelivery: deliveries.length === 0,
    duplicateAcks: Math.max(0, acks.length - 1),
    duplicateDeliveries: Math.max(0, deliveries.length - 1),
  }
}

function summarizeMessage(id, event) {
  const queues = [...event.queues.values()].map(pairQueue)
  const ackCount = queues.reduce((count, queue) => count + queue.acks.length, 0)
  const deliveryCount = queues.reduce((count, queue) => count + queue.deliveries.length, 0)
  return {
    outboxEventId: id, runRows: event.rows, queues, stages: event.stages,
    ackCount, deliveryCount, missingAck: ackCount === 0, missingDelivery: deliveryCount === 0,
  }
}

function stageSegments(row, stages) {
  const timestamps = new Map([['received', row.receivedEpochMs]])
  for (const { stage, epochMs } of stages) {
    if (!timestamps.has(stage) || epochMs < timestamps.get(stage)) timestamps.set(stage, epochMs)
  }
  return Object.fromEntries(Object.entries(wallSegments).map(([name, [start, end]]) => {
    const from = timestamps.get(start)
    const to = timestamps.get(end)
    return [name, from == null || to == null ? null : to - from]
  }))
}

function summarize(events, messages, missingIdRows) {
  const queues = messages.flatMap(message => message.queues)
  const deliveries = queues.flatMap(queue => queue.deliveries)
  const wallSamples = [...messages.flatMap(message => message.runRows), ...missingIdRows]
  const segments = Object.fromEntries([...mqSegments, ...Object.keys(wallSegments)].map(name => {
    const samples = mqSegments.includes(name) ? deliveries : wallSamples
    const values = samples.map(sample => sample.segments[name]).filter(value => value !== null)
    return [name, distribution(values, samples.length - values.length)]
  }))
  const byStage = new Map()
  for (const message of messages) {
    const observed = new Set()
    for (const { stage, durationNs } of message.stages) {
      if (!byStage.has(stage)) byStage.set(stage, { values: [], covered: 0 })
      const sample = byStage.get(stage)
      sample.values.push(durationNs)
      if (!observed.has(stage)) sample.covered++
      observed.add(stage)
    }
  }
  return {
    coverage: {
      runRows: events.length, missingOutboxEventId: missingIdRows.length, uniqueMessages: messages.length,
      duplicateRunRows: events.length - missingIdRows.length - messages.length,
      messagesWithoutAck: messages.filter(message => message.missingAck).length,
      messagesWithoutDelivery: messages.filter(message => message.missingDelivery).length,
      messagesWithMultipleAcks: messages.filter(message => message.ackCount > 1).length,
      messagesWithMultipleDeliveries: messages.filter(message => message.deliveryCount > 1).length,
      groupsWithoutAck: queues.filter(queue => queue.missingAck).length,
      groupsWithoutDelivery: queues.filter(queue => queue.missingDelivery).length,
      deliveriesWithoutAck: deliveries.filter(delivery => delivery.missingAck).length,
      deliveriesWithoutPull: deliveries.filter(delivery => delivery.missingPull).length,
    },
    segments,
    stages: Object.fromEntries([...byStage].map(([stage, { values, covered }]) => [
      stage, { coveredMessages: covered, missingMessages: messages.length - covered, durationNs: distribution(values, 0) },
    ])),
  }
}

function serialize(_key, value) {
  if (typeof value !== 'bigint') return value
  return Number.isSafeInteger(Number(value)) ? Number(value) : value.toString()
}

async function openRun(directory) {
  const requestFile = join(directory, 'r100.json')
  try {
    return { directory, requestFile, events: await readRun(requestFile) }
  } catch (error) {
    if (error.code !== 'ENOENT') throw error
    const offDirectory = join(directory, 'off')
    const offRequestFile = join(offDirectory, 'r100.json')
    try {
      return { directory: offDirectory, requestFile: offRequestFile, events: await readRun(offRequestFile) }
    } catch (offError) {
      throw offError.code === 'ENOENT' ? error : offError
    }
  }
}

async function main(args) {
  if (args.length === 1 && ['--help', '-h'].includes(args[0])) {
    console.log(usage)
    return
  }
  if (args.length > 1 || args[0]?.startsWith('-')) throw new Error(usage)
  const { directory, requestFile, events } = await openRun(args[0] ?? defaultRun)
  const logFile = join(directory, 'app.stdout.log')
  const byEventId = new Map()
  const missingIdRows = []
  for (const row of events) {
    const id = row.outboxEventId
    if (id === null) {
      missingIdRows.push(row)
      continue
    }
    if (!byEventId.has(id)) byEventId.set(id, { rows: [], queues: new Map(), stages: [] })
    byEventId.get(id).rows.push(row)
  }
  const { counts, perSecond } = await readLog(logFile, byEventId)
  const messages = [...byEventId].map(([id, event]) => {
    const message = summarizeMessage(id, event)
    for (const row of message.runRows) row.segments = stageSegments(row, message.stages)
    return message
  })
  for (const row of missingIdRows) row.segments = stageSegments(row, [])
  const summary = summarize(events, messages, missingIdRows)
  console.log(JSON.stringify({
    requestFile, logFile,
    methodology: {
      pairing: '按 outboxEventId、topic、broker、queue、offset 精确配对。每条投递使用同组在日志中出现的首条 ACK。全部原始记录均保留。',
      segments: 'MQ 分段按每条投递统计，缺失计为 null，负值参与最近秩百分位。纳秒时钟差值要求日志来自同一 JVM。',
      stages: '阶段耗时使用 CAP_STAGE 原始纳秒值。阶段之间的毫秒间隔按 r100.json 事件行统计，各阶段取最早的日志时间戳。',
      rates: '按 Unix 秒分桶，统计匹配到的日志记录次数，包含重复和排空期。未出现的秒或阶段视为零。',
      precision: '原始纳秒时间戳和 offset 使用十进制字符串。超出安全整数范围的纳秒差值或耗时也使用十进制字符串。',
    },
    log: counts, summary, perSecond, messages, missingIdRows,
  }, serialize, 2))
}

try {
  await main(process.argv.slice(2))
} catch (error) {
  console.error('第七轮 MQ 投递汇总失败：' + error.message)
  process.exitCode = 1
}
