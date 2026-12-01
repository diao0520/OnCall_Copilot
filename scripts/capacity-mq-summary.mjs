import { readFile } from 'node:fs/promises'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { join } from 'node:path'

const runDirectory = process.argv[2]
const rate = Number(process.argv[3] ?? 100)
if (!runDirectory || !Number.isInteger(rate) || rate < 1) {
  throw new Error('用法：node scripts/capacity-mq-summary.mjs <运行目录> [档位]')
}
const requestFile = join(runDirectory, 'r' + rate + '.json')
const logFile = join(runDirectory, 'app.stdout.log')
const output = await promisify(execFile)(process.execPath,
  [new URL('./capacity-aggregate-stages.mjs', import.meta.url).pathname.replace(/^\/(?=[A-Za-z]:)/, ''),
    '--log', logFile, requestFile], { maxBuffer: 128 * 1024 * 1024 })
const { runs: [stages] } = JSON.parse(output.stdout)
const run = JSON.parse(await readFile(requestFile, 'utf8'))
const log = await readFile(logFile, 'utf8')
const delivered = new Set(run.deliveries.map(([id]) => id))
const second = new Map()
for (const sample of run.requests) {
  if (sample.status !== 202) continue
  const bucket = Math.floor(sample.finishedMs / 1000)
  second.set(bucket, (second.get(bucket) ?? 0) + 1)
}
const published = stages.events.flatMap(event => event.stages.broker.map(sample => sample.epochMillis))
const received = stages.events.map(event => event.receivedEpochMs).filter(Number.isFinite)
const windowStart = run.queueSamples.length
  ? run.queueSamples[0].observedAt - 2000
  : Math.min(...received)
const windowEnd = windowStart + run.summary.durationMs
const pool = Array.from(log.matchAll(/CAP_MQ_POOL (\d+) (\d+) (\d+) (\d+) (\d+)/g), match => {
  const [epochMs, core, activeCallbacks, callbacksStarted, callbacksFinished] = match.slice(1).map(Number)
  return { epochMs, core, activeCallbacks, callbacksStarted, callbacksFinished }
}).filter(row => row.epochMs >= windowStart && row.epochMs <= windowEnd)
const queues = Array.from(log.matchAll(/CAP_MQ_QUEUE (\d+) (\d+) (-?\d+) (\d+) (-?\d+) (-?\d+)/g), match => {
  const [epochMs, queue, commitOffset, cached, cachedMinOffset, cachedMaxOffset] = match.slice(1).map(Number)
  return { epochMs, queue, commitOffset, cached, cachedMinOffset, cachedMaxOffset }
}).filter(row => row.epochMs >= windowStart && row.epochMs <= windowEnd)
const backlog = run.queueSamples.map(sample => ({
  ...sample, unpublished: sample.events - sample.published, unprocessed: sample.events - sample.processed,
  publishedNotProcessed: sample.published - sample.processed,
}))
const lastPool = pool.at(-1)
const firstPool = pool[0]
const duration = firstPool && lastPool ? (lastPool.epochMs - firstPool.epochMs) / 1000 : 0
console.log(JSON.stringify({
  run: run.summary,
  sampleCoverage: stages.summary.coverage, segments: stages.summary.segments, stages: stages.summary.stages,
  endpoints: {
    publishedCount: published.length,
    timedOutPersisted: run.requests.filter(sample => sample.code === 'TimeoutError' && delivered.has(sample.requestId)).length,
    coresObserved: [...new Set(pool.map(row => row.core))].sort(),
    peakActiveCallbacks: Math.max(0, ...pool.map(row => row.activeCallbacks)),
    peakQueueCache: Math.max(0, ...queues.map(row => row.cached)),
    callbacksStartedPerSecond: duration ? (lastPool.callbacksStarted - firstPool.callbacksStarted) / duration : null,
    callbacksFinishedPerSecond: duration ? (lastPool.callbacksFinished - firstPool.callbacksFinished) / duration : null,
  },
  perSecond202: Array.from(second, ([elapsedSecond, count]) => ({ elapsedSecond, count })),
  perSecondStages: stages.perSecond, backlog, pool, queues,
}, null, 2))
