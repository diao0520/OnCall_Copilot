import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { createHash, randomBytes, randomUUID } from 'node:crypto'
import { cpus } from 'node:os'
import { createServer } from 'node:net'
import { dirname, resolve } from 'node:path'
import { setTimeout as sleep } from 'node:timers/promises'

const [jar, reportPath] = process.argv.slice(2)
assert.ok(jar && reportPath, '用法：node scripts/rag-comparison.mjs <候选JAR> <报告路径>')
const base = 'http://127.0.0.1:18106'
const ollama = 'http://127.0.0.1:11444'
const milvus = 'http://127.0.0.1:19530'
const model = 'qwen3-embedding:0.6b'
const collection = 'oncall_rag_eval_' + randomUUID().replaceAll('-', '')
const service = 'rag-eval'
const environment = 'dev'
const password = randomBytes(24).toString('hex')
const secret = randomBytes(32).toString('hex')
const auth = 'Basic ' + Buffer.from('admin:' + password).toString('base64')

async function json(url, body, { method = body === undefined ? 'GET' : 'POST', authorization, status = 200, timeout = 45000 } = {}) {
  const response = await fetch(url, {
    method, redirect: 'error', signal: AbortSignal.timeout(timeout),
    headers: { 'Content-Type': 'application/json', ...(authorization ? { Authorization: authorization, 'X-OnCall-Client': 'web' } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const result = await response.json()
  assert.equal(response.status, status, url + ' ' + (result.code ?? ''))
  return result
}
const api = async (path, body, status) => (await json(base + '/api/v1' + path, body, { authorization: auth, status })).data
async function vector(path) {
  const result = await json(milvus + '/v2/vectordb/collections/' + path, { collectionName: collection })
  assert.equal(result.code, 0, 'Milvus collections/' + path)
  return result.data
}
const expected = { BM25: 'BM25_V1', DENSE: 'DENSE_V1', HYBRID: 'HYBRID_RRF_V1' }
async function search(query, strategy, partialIndex = false) {
  const start = performance.now()
  const result = await api('/knowledge/search', { query, strategy, service, environment, limit: 5, allowFallback: false })
  const ms = performance.now() - start
  assert.equal(result.strategy, expected[strategy])
  const expectedReason = partialIndex && strategy !== 'BM25' ? 'PARTIAL_VECTOR_INDEX' : null
  assert.equal(result.degraded, expectedReason !== null, strategy + ' ' + query)
  assert.equal(result.degradedReason, expectedReason, strategy + ' ' + query)
  const hits = result.items
  const documents = [...new Set(hits.map(hit => hit.docId))]
  return { ms, hits, documents, sessionId: result.retrievalSessionId }
}
async function wait(action, accept, label, timeoutMs = 90_000) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    const value = await action()
    if (accept(value)) return value
    await sleep(500)
  }
  throw Error('等待超时 ' + label)
}
const uploadBody = doc => ({
  title: doc.title, docType: 'RUNBOOK', service, environment, visibility: 'SCOPE',
  filename: doc.id + '.md', content: doc.content,
})
async function detailWhenChunked({ docId, versionId }) {
  return wait(() => api('/knowledge/documents/' + docId), response => {
    const version = response.versions.find(item => item.versionId === versionId)
    assert.notEqual(version?.status, 'FAILED', version?.errorCode)
    return version?.status === 'CHUNKED'
  }, '切片 ' + docId)
}
async function publish(accepted) {
  const detail = await detailWhenChunked(accepted)
  const path = '/knowledge/documents/' + accepted.docId
  return api(path + '/publish', { versionId: accepted.versionId, expectedVersion: detail.version })
}
async function index(accepted, published) {
  const path = '/knowledge/documents/' + accepted.docId
  const queued = await api(path + '/vector-index', { versionId: accepted.versionId, expectedVersion: published.version }, 202)
  const indexed = await wait(() => api('/knowledge/vector-indexes/' + queued.indexId), result => {
    assert.notEqual(result.status, 'FAILED', result.errorCode)
    return result.status === 'READY'
  }, '索引 ' + accepted.docId)
  assert.equal(indexed.collection, collection)
  assert.equal(indexed.embeddingModel, model)
}
async function publishAndIndex(accepted) {
  await index(accepted, await publish(accepted))
}

function score(retrieved, labels) {
  const ranks = retrieved.flatMap((id, position) => labels.includes(id) ? [position + 1] : [])
  const ideal = labels.slice(0, 5).reduce((sum, _, i) => sum + 1 / Math.log2(i + 2), 0)
  return {
    recallAt5: labels.length ? ranks.length / labels.length : null,
    reciprocalRank: labels.length ? (ranks.length ? 1 / ranks[0] : 0) : null,
    ndcgAt5: ideal ? ranks.reduce((sum, rank) => sum + 1 / Math.log2(rank + 1), 0) / ideal : null,
  }
}
function summarize(rows) {
  const answerable = rows.filter(row => row.relevantDocIds.length)
  const negatives = rows.filter(row => !row.relevantDocIds.length)
  const average = key => answerable.length
    ? answerable.reduce((sum, row) => sum + row.metrics[key], 0) / answerable.length : null
  const latencies = rows.flatMap(row => row.latencySamplesMs).sort((a, b) => a - b)
  const withHardNegativeLabels = rows.filter(row => row.hardNegativeOutranksRelevant !== null)
  const percentile = p => latencies[Math.ceil(p * latencies.length) - 1]
  return {
    answerable: answerable.length, noEvidence: negatives.length,
    recallAt5: average('recallAt5'), mrrAt5: average('reciprocalRank'), ndcgAt5: average('ndcgAt5'),
    noEvidenceEmptyRate: negatives.length ? negatives.filter(row => !row.retrievedDocIds.length).length / negatives.length : null,
    hardNegativeLabeledCases: withHardNegativeLabels.length,
    hardNegativeOutrankRate: withHardNegativeLabels.length
      ? withHardNegativeLabels.filter(row => row.hardNegativeOutranksRelevant).length / withHardNegativeLabels.length : null,
    stableChunkRankCases: rows.filter(row => row.sameChunkOrder).length,
    latencyMs: { count: latencies.length, p50: percentile(0.5), p95: percentile(0.95), max: latencies.at(-1) },
  }
}

const fixtureDir = 'alert-service/src/test/resources/'
const corpus = JSON.parse(await readFile(fixtureDir + 'rag-eval.v1.json', 'utf8'))
const corpusIds = new Set(corpus.documents.map(doc => doc.id))
const baseSet = JSON.parse(await readFile(fixtureDir + 'rag-eval-holdout.v1.json', 'utf8'))
const additions = JSON.parse(await readFile(fixtureDir + 'rag-eval-holdout-additions.v2.json', 'utf8'))
const heldOut = { version: 'oncall-rag-holdout-v2', questions: [...baseSet.questions, ...additions.questions] }
const normalizeQuestion = question => question.normalize('NFKC').replace(/[^\p{L}\p{N}]/gu, '').toLowerCase()
const previousQueries = new Set(corpus.cases.map(item => normalizeQuestion(item.query)))
assert.ok(heldOut.questions.length >= 50)
assert.equal(new Set(heldOut.questions.map(item => normalizeQuestion(item.question))).size, heldOut.questions.length)
assert.equal(new Set(heldOut.questions.map(question => question.id)).size, heldOut.questions.length)
for (const item of heldOut.questions) {
  assert.ok(item.question.trim() && !previousQueries.has(normalizeQuestion(item.question)), item.id)
  const negatives = item.hardNegativeDocIds ?? []
  assert.ok(item.relevantDocIds.every(id => corpusIds.has(id)), item.id)
  assert.ok(negatives.every(id => corpusIds.has(id) && !item.relevantDocIds.includes(id)), item.id)
  assert.equal(item.relevantDocIds.length === 0, item.stratum === 'no_evidence', item.id)
}

const listener = createServer()
listener.listen(18106, '127.0.0.1')
await once(listener, 'listening')
await new Promise(resolveClose => listener.close(resolveClose))
let app, exited, ownedCollection = false, report
try {
  await wait(async () => {
    try { return (await fetch('http://127.0.0.1:19091/healthz', { signal: AbortSignal.timeout(1000) })).ok }
    catch { return false }
  }, Boolean, 'Milvus 健康')
  assert.equal((await vector('has')).has, false)
  ownedCollection = true
  const warmup = await json(ollama + '/v1/embeddings', { model, input: ['检索基准启动'] }, { timeout: 120_000 })
  assert.equal(warmup.data[0].embedding.length, 1024)
  const modelList = await json(ollama + '/api/tags')
  const embeddingDigest = modelList.models.find(item => item.name === model)?.digest
  assert.ok(embeddingDigest, '缺少本地 Embedding 模型摘要')

  const env = {
    ...Object.fromEntries(Object.entries(process.env).filter(([key]) => !/^(ONCALL_|SPRING_|SERVER_PORT)/i.test(key))),
    SERVER_PORT: '18106', SPRING_PROFILES_ACTIVE: 'local',
    SPRING_DATASOURCE_URL: 'jdbc:h2:mem:rag-comparison;MODE=MySQL;DB_CLOSE_DELAY=-1',
    ONCALL_ADMIN_PASSWORD: password, ONCALL_OPERATOR_PASSWORD: randomBytes(24).toString('hex'), ONCALL_WEBHOOK_SECRET: secret,
    ONCALL_MESSAGING_MODE: 'local', ONCALL_WORKER_ENABLED: 'false', ONCALL_NOTIFICATION_ENABLED: 'false',
    ONCALL_KNOWLEDGE_WORKER_ENABLED: 'true', ONCALL_VECTOR_ENABLED: 'true', ONCALL_VECTOR_WORKER_ENABLED: 'true',
    ONCALL_EMBEDDING_PROVIDER: 'LOCAL', ONCALL_LOCAL_EMBEDDING_ENDPOINT: ollama + '/v1/embeddings',
    ONCALL_LOCAL_EMBEDDING_MODEL: model, ONCALL_LOCAL_EMBEDDING_DIMENSION: '1024',
    ONCALL_LOCAL_EMBEDDING_REVISION: 'rag-comparison-v1', ONCALL_LOCAL_EMBEDDING_COLLECTION: collection,
    ONCALL_MILVUS_ENDPOINT: milvus, ONCALL_LLM_ENABLED: 'false',
  }
  const java = process.env.JAVA_HOME ? resolve(process.env.JAVA_HOME, 'bin', 'java.exe') : 'java'
  app = spawn(java, ['-jar', resolve(jar)], { env, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
  exited = once(app, 'exit')
  exited.catch(() => {})
  let appLog = ''
  for (const stream of [app.stdout, app.stderr]) stream.on('data', data => { appLog = (appLog + data).slice(-24000) })
  await wait(async () => {
    if (app.exitCode !== null) throw Error(appLog.replaceAll(password, '[REDACTED]').replaceAll(secret, '[REDACTED]'))
    try { return (await fetch(base + '/actuator/health', { signal: AbortSignal.timeout(1000) })).ok }
    catch { return false }
  }, Boolean, '隔离应用')
  const capability = await api('/knowledge/retrieval-capabilities')
  assert.equal(capability.vectorEnabled, true)
  assert.equal(capability.collection, collection)
  const docs = new Map()
  const uploads = []
  for (const item of corpus.documents) {
    const accepted = await api('/knowledge/documents', uploadBody(item), 202)
    docs.set(accepted.docId, item.id)
    uploads.push(accepted)
  }
  for (const accepted of uploads) await publishAndIndex(accepted)
  console.log('真实索引已就绪，共 ' + docs.size + ' 篇。')

  const strategies = Object.keys(expected)
  for (const strategy of strategies) await search('公共预热查询', strategy)
  const rows = []
  const repetitions = 3
  for (const [i, item] of heldOut.questions.entries()) {
    const perStrategy = new Map()
    for (let repeat = 0; repeat < repetitions; repeat++) {
      for (let offset = 0; offset < strategies.length; offset++) {
        const strategy = strategies[(i + repeat + offset) % strategies.length]
        const result = await search(item.question, strategy)
        const retrievedChunks = result.hits.map(hit => {
          assert.ok(docs.has(hit.docId), '隔离集合不应返回语料外文档')
          return { ...hit, docId: docs.get(hit.docId) }
        })
        const previous = perStrategy.get(strategy)
        if (previous) {
          previous.latencySamplesMs.push(result.ms)
          previous.sameChunkOrder &&= retrievedChunks.length === previous.retrievedChunks.length
            && retrievedChunks.every((chunk, index) => chunk.chunkId === previous.retrievedChunks[index].chunkId)
          continue
        }
        const retrievedDocIds = [...new Set(retrievedChunks.map(chunk => chunk.docId))]
        const hardNegativeDocIds = item.hardNegativeDocIds ?? []
        const firstRelevant = retrievedDocIds.findIndex(id => item.relevantDocIds.includes(id))
        const firstHardNegative = retrievedDocIds.findIndex(id => hardNegativeDocIds.includes(id))
        const row = {
          id: item.id, question: item.question, stratum: item.stratum, strategy, actualStrategy: expected[strategy],
          relevantDocIds: item.relevantDocIds, hardNegativeDocIds, retrievedDocIds, retrievedChunks,
          latencyMs: result.ms, latencySamplesMs: [result.ms], sameChunkOrder: true,
          hardNegativeOutranksRelevant: hardNegativeDocIds.length
            ? firstHardNegative >= 0 && (firstRelevant < 0 || firstHardNegative < firstRelevant)
            : null,
          metrics: score(retrievedDocIds, item.relevantDocIds),
        }
        perStrategy.set(strategy, row)
        rows.push(row)
      }
    }
    if ((i + 1) % 10 === 0) console.log('已完成 ' + (i + 1) + ' 道问题的三策略检索。')
  }

  const probe = {
    id: 'version-probe', title: '栖霞隔离探针',
    content: '# 栖霞隔离探针\n旧版回放标尺条目 qi-xia-v1 仅供迁移校验。',
  }
  const oldVersion = await api('/knowledge/documents', uploadBody(probe), 202)
  await publishAndIndex(oldVersion)
  const path = '/knowledge/documents/' + oldVersion.docId
  const current = await api(path)
  const draft = await api(path + '/versions', {
    ...uploadBody({ ...probe, content: '# 栖霞隔离探针\n新版本回放标尺 qi-xia-v2 要求双重观测。' }),
    expectedVersion: current.version,
  }, 202)
  await detailWhenChunked(draft)
  const oldSessions = new Map()
  for (const strategy of strategies) {
    const result = await search(probe.title, strategy)
    assert.ok(result.hits.some(hit => hit.docId === oldVersion.docId && hit.versionId === oldVersion.versionId), strategy)
    assert.ok(result.hits.every(hit => hit.versionId !== draft.versionId), strategy)
    oldSessions.set(strategy, result.sessionId)
  }
  const changed = await publish(draft)
  for (const strategy of strategies) {
    const beforeReady = await search(probe.title, strategy, true)
    assert.ok(beforeReady.hits.every(hit => hit.versionId !== oldVersion.versionId), strategy)
    const replay = await api('/knowledge/retrieval-sessions/' + oldSessions.get(strategy))
    assert.ok(replay.items.every(hit => hit.versionId !== oldVersion.versionId), strategy)
  }
  await index(draft, changed)
  const newSessions = new Map()
  for (const strategy of strategies) {
    const result = await search(probe.title, strategy)
    assert.ok(result.hits.some(hit => hit.docId === oldVersion.docId && hit.versionId === draft.versionId), strategy)
    assert.ok(result.hits.every(hit => hit.versionId !== oldVersion.versionId), strategy)
    newSessions.set(strategy, result.sessionId)
  }
  const latest = await api(path)
  await json(base + '/api/v1' + path + '?expectedVersion=' + latest.version, undefined,
    { method: 'DELETE', status: 202, authorization: auth })

  const expiry = new Date(Date.now() + 25_000)
  const expiring = { id: 'expiry-probe', title: '琥珀截止探针', content: '# 琥珀截止探针\n琥珀采样窗口临时阈值。' }
  const ephemeral = await api('/knowledge/documents', { ...uploadBody(expiring), effectiveTo: expiry.toISOString() }, 202)
  await publishAndIndex(ephemeral)
  const versionChecks = {}
  const expiringSessions = new Map()
  for (const strategy of strategies) {
    const beforeExpiry = await search(expiring.title, strategy)
    assert.ok(beforeExpiry.hits.some(hit => hit.docId === ephemeral.docId), strategy)
    expiringSessions.set(strategy, beforeExpiry.sessionId)
    assert.ok((await search(probe.title, strategy)).hits.every(hit => hit.docId !== draft.docId), strategy)
    assert.ok((await api('/knowledge/retrieval-sessions/' + newSessions.get(strategy))).items
      .every(hit => hit.docId !== draft.docId), strategy)
  }
  await sleep(Math.max(0, expiry.getTime() - Date.now()) + 200)
  for (const strategy of strategies) {
    assert.ok((await search(expiring.title, strategy)).hits.every(hit => hit.docId !== ephemeral.docId), strategy)
    assert.ok((await api('/knowledge/retrieval-sessions/' + expiringSessions.get(strategy))).items
      .every(hit => hit.docId !== ephemeral.docId), strategy)
    versionChecks[strategy] = {
      draftExcluded: true, displacedVersionExcludedBeforeReplacementIndex: true,
      partialIndexReportedDuringReplacement: strategy !== 'BM25',
      displacedVersionExcludedDuringReplay: true, newVersionReturned: true,
      deletedExcluded: true, deletedExcludedDuringReplay: true,
      expiredExcluded: true, expiredExcludedDuringReplay: true,
    }
  }
  const byStrategy = Object.fromEntries(strategies.map(strategy => {
    const matches = rows.filter(row => row.strategy === strategy)
    const strata = [...new Set(matches.map(row => row.stratum))]
    return [strategy, {
      overall: summarize(matches),
      byStratum: Object.fromEntries(strata.map(stratum => [stratum, summarize(matches.filter(row => row.stratum === stratum))])),
    }]
  }))
  report = {
    status: 'PASS', validatedAt: new Date().toISOString(), corpus: corpus.version, documents: docs.size,
    holdout: heldOut.version, questions: heldOut.questions.length, embeddingModel: model, vectorStore: 'Milvus',
    k: 5, depthUnit: '去重后的前五条切片文档', latency: '预热后端到端串行 HTTP，每题轮换策略顺序',
    generationQuality: 'SEPARATE_COMPARISON', repetitions, nodeVersion: process.version,
    javaPackageSha256: createHash('sha256').update(await readFile(jar)).digest('hex'),
    embeddingModelDigest: embeddingDigest, cpu: cpus()[0]?.model, byStrategy, versionChecks, rows,
  }
} finally {
  try {
    if (app && app.exitCode === null && app.signalCode === null) {
      app.kill()
      await exited
    }
  } finally {
    if (ownedCollection && (await vector('has')).has) await vector('drop')
    if (ownedCollection) assert.equal((await vector('has')).has, false)
  }
}
await mkdir(dirname(resolve(reportPath)), { recursive: true })
await writeFile(reportPath, JSON.stringify({ ...report, cleanupComplete: true }, null, 2) + '\n')
console.log(JSON.stringify(report.byStrategy, null, 2))

