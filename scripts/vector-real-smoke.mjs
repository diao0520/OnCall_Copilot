import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { parseEnv } from 'node:util'
import { randomBytes, randomUUID } from 'node:crypto'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'

// Only loopback services are used. This checks integration, not retrieval quality.
const root = fileURLToPath(new URL('..', import.meta.url))
const settings = parseEnv(await readFile(join(root, '.local', '.env'), 'utf8'))
const runId = randomUUID().replaceAll('-', '')
const service = 'vector-real-' + runId
const collection = 'real_smoke_' + runId
const password = randomBytes(24).toString('hex')
const operatorPassword = randomBytes(24).toString('hex')
const base = 'http://127.0.0.1:18089'
const milvus = 'http://127.0.0.1:19530/v2/vectordb'
const embeddingEndpoint = 'http://127.0.0.1:11434/v1/embeddings'
const model = 'qwen3-embedding:0.6b'
const auth = 'Basic ' + Buffer.from('admin:' + password).toString('base64')
const operatorAuth = 'Basic ' + Buffer.from('operator:' + operatorPassword).toString('base64')
const source = '# HikariPool\n连接池排查步骤。\n检查活跃连接数量、等待线程和长事务。\n本文仅用于本地真实向量链路验收，不执行任何命令。'
const environment = {
  ...process.env, ...settings, ...(process.env.JAVA_HOME ? { JAVA_HOME: process.env.JAVA_HOME } : {}),
  SERVER_PORT: '18089', SPRING_PROFILES_ACTIVE: 'mysql',
  ONCALL_MESSAGING_MODE: 'local', ONCALL_WORKER_ENABLED: 'false',
  ONCALL_NOTIFICATION_ENABLED: 'false', ONCALL_ADMIN_PASSWORD: password,
  ONCALL_OPERATOR_PASSWORD: operatorPassword, ONCALL_SCOPE_SERVICES: 'order-service',
  ONCALL_SCOPE_ENVIRONMENTS: 'dev', ONCALL_KNOWLEDGE_WORKER_ENABLED: 'true',
  ONCALL_VECTOR_ENABLED: 'true', ONCALL_VECTOR_WORKER_ENABLED: 'true',
  ONCALL_EMBEDDING_PROVIDER: 'LOCAL', ONCALL_LOCAL_EMBEDDING_ENDPOINT: embeddingEndpoint,
  ONCALL_LOCAL_EMBEDDING_MODEL: model, ONCALL_LOCAL_EMBEDDING_DIMENSION: '1024',
  ONCALL_LOCAL_EMBEDDING_REVISION: 'ollama-qwen3-embedding-0.6b-v1',
  ONCALL_LOCAL_EMBEDDING_COLLECTION: collection,
  ONCALL_MILVUS_ENDPOINT: 'http://127.0.0.1:19530', ONCALL_MILVUS_TOKEN: '',
  ONCALL_LLM_ENABLED: 'false',
  SPRING_DATASOURCE_URL: settings.ONCALL_DB_URL,
  SPRING_DATASOURCE_USERNAME: settings.ONCALL_DB_USER,
  SPRING_DATASOURCE_PASSWORD: settings.ONCALL_DB_PASSWORD,
}
delete environment.SPRING_APPLICATION_JSON
let app, docId, versionId, report
let ownsCollection = false, log = ''
const delay = ms => new Promise(resolve => setTimeout(resolve, ms))
function safeLog() {
  let result = log
  for (const [key, value] of Object.entries(environment)) {
    if (/PASSWORD|SECRET|TOKEN|WEBHOOK|API_KEY/i.test(key) && value) result = result.replaceAll(value, '[REDACTED]')
  }
  return result
}
async function poll(action, predicate, label, timeoutMs = 120000) {
  const until = Date.now() + timeoutMs
  while (Date.now() < until) {
    const result = await action()
    if (predicate(result)) return result
    await delay(500)
  }
  throw Error('超时：' + label)
}
async function api(path, method = 'GET', body, status = 200, authorization = auth) {
  const response = await fetch(base + '/api/v1' + path, {
    method, headers: { Authorization: authorization, 'Content-Type': 'application/json', 'X-OnCall-Client': 'web' },
    body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(30000),
  })
  assert.equal(response.status, status, path)
  return (await response.json()).data
}
async function vector(route, body) {
  const response = await fetch(milvus + route, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ collectionName: collection, ...body }), signal: AbortSignal.timeout(30000),
  })
  assert.equal(response.status, 200, 'Milvus ' + route)
  const result = await response.json()
  assert.equal(result.code, 0, 'Milvus ' + route + ' 返回错误码')
  return result.data
}
async function search(strategy, authorization = auth, fallback = false, status = 200) {
  return api('/knowledge/search', 'POST', {
    query: 'HikariPool', service, environment: 'dev', strategy, allowFallback: fallback, limit: 5,
  }, status, authorization)
}
async function storedVersion() {
  return vector('/entities/query', {
    filter: 'version_id == "' + versionId + '"', outputFields: ['id', 'version_id'],
    consistencyLevel: 'Strong', limit: 100,
  })
}
try {
  assert.equal((await vector('/collections/has', {})).has, false, '随机验收集合必须尚不存在')
  ownsCollection = true
  const warmup = await fetch(embeddingEndpoint, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ model, input: ['HikariPool 连接池排查'] }), signal: AbortSignal.timeout(120000),
  })
  assert.equal(warmup.status, 200, '真实本地 Embedding 预热')
  const warmupData = await warmup.json()
  assert.equal(warmupData.data[0].embedding.length, 1024)
  assert.ok(warmupData.data[0].embedding.every(Number.isFinite))
  app = spawn(join(environment.JAVA_HOME, 'bin/java.exe'), [
    '-jar', join(root, 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar'),
  ], { cwd: root, env: environment, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
  let spawnError
  app.on('error', error => { spawnError = error })
  for (const stream of [app.stdout, app.stderr]) stream.on('data', value => { log = (log + value).slice(-20000) })
  await poll(async () => {
    if (spawnError) throw spawnError
    if (app.exitCode !== null) throw Error(safeLog())
    try { return (await fetch(base + '/actuator/health', { signal: AbortSignal.timeout(3000) })).ok } catch { return false }
  }, Boolean, '独立验收应用启动')
  const capabilities = await api('/knowledge/retrieval-capabilities')
  assert.equal(capabilities.vectorEnabled, true)
  assert.equal(capabilities.embeddingModel, model)
  assert.equal(capabilities.dimension, 1024)
  assert.equal(capabilities.collection, collection)
  const accepted = await api('/knowledge/documents', 'POST', {
    title: '本地真实向量验收 ' + runId, docType: 'RUNBOOK', service, environment: 'dev',
    visibility: 'SCOPE', filename: 'real-smoke.md', content: source,
  }, 202)
  docId = accepted.docId
  versionId = accepted.versionId
  let doc = await poll(() => api('/knowledge/documents/' + docId), d => d.versions[0].status === 'CHUNKED', '真实文档切片')
  assert.equal((await search('KEYWORD', auth, true)).items.length, 0, '未发布文档不可检索')
  const chunks = await api('/knowledge/documents/' + docId + '/versions/' + versionId + '/chunks')
  assert.ok(chunks.length > 0)
  doc = await api('/knowledge/documents/' + docId + '/publish', 'POST', { versionId, expectedVersion: doc.version })
  const index = await api('/knowledge/documents/' + docId + '/vector-index', 'POST', { versionId, expectedVersion: doc.version }, 202)
  const ready = await poll(() => api('/knowledge/vector-indexes/' + index.indexId), i => i.status === 'READY' || i.status === 'FAILED', '真实向量索引')
  assert.equal(ready.status, 'READY', '真实索引失败：' + (ready.errorCode ?? '未知错误'))
  assert.equal(ready.dimension, 1024)
  assert.equal(ready.embeddingModel, model)
  assert.equal(ready.collection, collection)
  const stored = await storedVersion()
  assert.equal(stored.length, chunks.length, 'Milvus 真实存储切片数')
  assert.deepEqual(stored.map(entry => entry.id).sort(), chunks.map(chunk => chunk.chunkId).sort())
  const dense = await search('DENSE')
  assert.equal(dense.strategy, 'DENSE_V1')
  assert.equal(dense.degraded, false)
  assert.ok(dense.items.length > 0)
  for (const hit of dense.items) {
    assert.equal(hit.docId, docId)
    assert.equal(hit.versionId, versionId)
    const chunk = chunks.find(c => c.chunkId === hit.chunkId)
    assert.ok(chunk)
    assert.equal(hit.startLine, chunk.startLine)
    assert.equal(hit.endLine, chunk.endLine)
    assert.equal(hit.textContent, chunk.textContent)
    assert.equal(hit.textContent, source.split('\n').slice(hit.startLine - 1, hit.endLine).join('\n'))
    assert.ok(hit.startLine >= 1 && hit.endLine >= hit.startLine && hit.endLine <= source.split('\n').length)
  }
  const hybrid = await search('HYBRID')
  assert.equal(hybrid.strategy, 'HYBRID_RRF_V1')
  assert.equal(hybrid.degraded, false)
  assert.equal(hybrid.items[0].docId, docId)
  assert.ok(hybrid.items[0].score > 0 && hybrid.items[0].score < 1)
  assert.ok(hybrid.items.some(hit => hit.keywordRank > 0 && hit.denseRank > 0))
  await api('/knowledge/documents/' + docId, 'GET', undefined, 403, operatorAuth)
  assert.equal((await search('KEYWORD', operatorAuth, true)).items.length, 0)
  await search('DENSE', operatorAuth, false, 503)
  await api('/knowledge/retrieval-sessions/' + dense.retrievalSessionId, 'GET', undefined, 404, operatorAuth)
  assert.ok((await api('/knowledge/retrieval-sessions/' + dense.retrievalSessionId)).items.length > 0)
  doc = await api('/knowledge/documents/' + docId)
  await api('/knowledge/documents/' + docId + '?expectedVersion=' + doc.version, 'DELETE', undefined, 202)
  docId = null
  assert.equal((await api('/knowledge/retrieval-sessions/' + dense.retrievalSessionId)).items.length, 0)
  await poll(storedVersion, entries => entries.length === 0, '真实 Milvus 删除补偿')
  report = {
    kind: 'REAL_LOCAL_EMBEDDING_MYSQL_MILVUS_INTEGRATION', validatedAt: new Date().toISOString(),
    realMySql: true, realMilvus: true, realEmbedding: true, embeddingModel: model, dimension: 1024,
    collection, indexedChunks: chunks.length, draftExcluded: true, vectorReady: true,
    dense: true, hybridRrf: true, citationLines: true, operatorScopeDenied: true,
    sessionOwnerDenied: true, sessionPermissionRecheck: true, deleteCleanup: true,
    externalApiCalled: false, wecomEnabled: false, modelQualityEvaluated: false,
  }
} finally {
  const errors = []
  if (docId && app && app.exitCode === null) {
    try {
      const doc = await api('/knowledge/documents/' + docId)
      await api('/knowledge/documents/' + docId + '?expectedVersion=' + doc.version, 'DELETE', undefined, 202)
      if (versionId && (await vector('/collections/has', {})).has) await poll(storedVersion, entries => entries.length === 0, '失败清理向量补偿')
    } catch { errors.push('验收文档或向量删除补偿') }
  }
  if (app && app.exitCode === null && app.pid) {
    try {
      const ended = once(app, 'exit')
      app.kill()
      let timer
      try { await Promise.race([ended, new Promise((_, reject) => { timer = setTimeout(() => reject(Error('退出超时')), 15000) })]) }
      finally { clearTimeout(timer) }
    } catch { errors.push('验收子进程停止') }
  }
  if (ownsCollection) {
    try {
      assert.match(collection, /^real_smoke_[a-f0-9]{32}$/)
      if ((await vector('/collections/has', {})).has) await vector('/collections/drop', {})
    } catch { errors.push('本次随机验收集合删除') }
  }
  if (errors.length) throw Error('验收清理待处理：' + errors.join('、'))
}
await mkdir(join(root, 'docs/verification'), { recursive: true })
await writeFile(join(root, 'docs/verification/vector-real-smoke.json'), JSON.stringify({ ...report, cleanupComplete: true }, null, 2) + '\n')
console.log('真实本地向量链路验收通过：MySQL、Ollama 1024维、Milvus、Dense/Hybrid、权限与删除补偿；未调用外部 API 或企业微信。')
