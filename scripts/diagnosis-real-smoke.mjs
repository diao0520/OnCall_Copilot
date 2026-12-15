import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { createServer } from 'node:net'
import { parseEnv } from 'node:util'
import { randomBytes, randomUUID } from 'node:crypto'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { signature } from './demo-alert.mjs'

// Real local integration only. Never stops or reconfigures the user's model services.
const root = fileURLToPath(new URL('..', import.meta.url))
const settings = parseEnv(await readFile(join(root, '.local', '.env'), 'utf8'))
if (settings.ONCALL_NOTIFICATION_ENABLED === 'true') throw new Error('正式通知已启用，禁止共享业务库运行合成告警诊断smoke；请使用隔离H2诊断评测。')
const runId = randomUUID().replaceAll('-', '')
const service = 'diagnosis-real-' + runId
const collection = 'diagnosis_smoke_' + runId
const title = 'HikariPool 连接池等待 ' + runId
const password = randomBytes(24).toString('hex')
const operatorPassword = randomBytes(24).toString('hex')
const secret = randomBytes(32).toString('hex')
const authorization = 'Basic ' + Buffer.from('admin:' + password).toString('base64')
const operatorAuth = 'Basic ' + Buffer.from('operator:' + operatorPassword).toString('base64')
const web = 'http://127.0.0.1:15177'
const milvus = 'http://127.0.0.1:19530/v2/vectordb'
const appJar = join(root, 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar')
const source = '# HikariPool 连接池等待\n历史案例中连接池耗尽可能导致 HikariPool 等待线程增加，不能据此确认当前根因。\n人工核查活跃连接数、最大连接数、等待线程与慢事务。\n尚需实时指标与原始日志确认。'
const environment = {
  ...process.env, ...settings, ...(process.env.JAVA_HOME ? { JAVA_HOME: process.env.JAVA_HOME } : {}),
  SPRING_PROFILES_ACTIVE: 'mysql', ONCALL_MESSAGING_MODE: 'local',
  ONCALL_WORKER_ENABLED: 'true', ONCALL_NOTIFICATION_ENABLED: 'false',
  ONCALL_ADMIN_PASSWORD: password, ONCALL_OPERATOR_PASSWORD: operatorPassword,
  ONCALL_WEBHOOK_SECRET: secret, ONCALL_SCOPE_SERVICES: 'order-service', ONCALL_SCOPE_ENVIRONMENTS: 'dev',
  ONCALL_KNOWLEDGE_WORKER_ENABLED: 'true', ONCALL_VECTOR_ENABLED: 'true', ONCALL_VECTOR_WORKER_ENABLED: 'true',
  ONCALL_DIAGNOSIS_WORKER_ENABLED: 'true', ONCALL_EMBEDDING_PROVIDER: 'LOCAL',
  ONCALL_LOCAL_EMBEDDING_ENDPOINT: 'http://127.0.0.1:11434/v1/embeddings',
  ONCALL_LOCAL_EMBEDDING_MODEL: 'qwen3-embedding:0.6b', ONCALL_LOCAL_EMBEDDING_DIMENSION: '1024',
  ONCALL_LOCAL_EMBEDDING_REVISION: 'ollama-qwen3-embedding-0.6b-v1', ONCALL_LOCAL_EMBEDDING_COLLECTION: collection,
  ONCALL_MILVUS_ENDPOINT: 'http://127.0.0.1:19530', ONCALL_MILVUS_TOKEN: '',
  ONCALL_LLM_ENABLED: 'true', ONCALL_LLM_PROVIDER: 'LOCAL', ONCALL_LOCAL_LLM_MODEL: 'qwen3:1.7b',
  ONCALL_LOCAL_LLM_ENDPOINT: 'http://127.0.0.1:11434/v1/chat/completions', ONCALL_LLM_TIMEOUT_SECONDS: '120',
  SPRING_DATASOURCE_URL: settings.ONCALL_DB_URL, SPRING_DATASOURCE_USERNAME: settings.ONCALL_DB_USER,
  SPRING_DATASOURCE_PASSWORD: settings.ONCALL_DB_PASSWORD,
}
delete environment.SPRING_APPLICATION_JSON
const children = new Set(), logs = new Map()
const sessionIds = new Set()
let app, frontend, browser, base = 'http://127.0.0.1:18090', docId, versionId, ownsCollection = false, report
const delay = ms => new Promise(resolve => setTimeout(resolve, ms))
const terminal = status => ['COMPLETED', 'FAILED', 'PARTIAL', 'CANCELLED'].includes(status)
function safeLog(child) {
  let value = logs.get(child) ?? ''
  for (const [key, secretValue] of Object.entries(environment)) {
    if (/PASSWORD|SECRET|TOKEN|WEBHOOK|API_KEY/i.test(key) && secretValue) value = value.replaceAll(secretValue, '[REDACTED]')
  }
  return value
}
function start(command, args, childEnvironment, cwd = root) {
  const child = spawn(command, args, { cwd, env: childEnvironment, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
  children.add(child); logs.set(child, '')
  let spawnError
  child.on('error', error => { spawnError = error })
  child.startError = () => spawnError
  for (const stream of [child.stdout, child.stderr]) stream.on('data', value => logs.set(child, (logs.get(child) + value).slice(-18000)))
  return child
}
async function stop(child) {
  if (!child || child.exitCode !== null || !child.pid) return
  const exited = once(child, 'exit')
  child.kill()
  let timer
  try { await Promise.race([exited, new Promise((_, reject) => { timer = setTimeout(() => reject(Error('测试子进程退出超时')), 15000) })]) }
  finally { clearTimeout(timer) }
  children.delete(child)
}
async function poll(action, predicate, label, timeout = 150000) {
  const until = Date.now() + timeout
  while (Date.now() < until) {
    const result = await action()
    if (predicate(result)) return result
    await delay(500)
  }
  throw Error('超时：' + label)
}
async function assertPortFree(port) {
  const server = createServer()
  server.listen(port, '127.0.0.1')
  await once(server, 'listening')
  await new Promise(resolve => server.close(resolve))
}
async function ready(url, child) {
  await poll(async () => {
    if (child.startError()) throw child.startError()
    if (child.exitCode !== null) throw Error('测试服务启动失败：' + safeLog(child))
    try { return (await fetch(url, { signal: AbortSignal.timeout(3000) })).ok } catch { return false }
  }, Boolean, '测试服务启动', 60000)
}
async function startApp(port, overrides = {}) {
  base = 'http://127.0.0.1:' + port
  app = start(join(environment.JAVA_HOME, 'bin/java.exe'), ['-jar', appJar], { ...environment, SERVER_PORT: String(port), ...overrides })
  await ready(base + '/actuator/health', app)
}
async function api(path, method = 'GET', body, status = 200, auth = authorization, headers = {}) {
  const response = await fetch(base + '/api/v1' + path, {
    method, signal: AbortSignal.timeout(30000),
    headers: { Authorization: auth, 'Content-Type': 'application/json', 'X-OnCall-Client': 'web', ...headers },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  assert.equal(response.status, status, method + ' ' + path)
  return (await response.json()).data
}
async function vector(route, body = {}) {
  const response = await fetch(milvus + route, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ collectionName: collection, ...body }), signal: AbortSignal.timeout(30000) })
  assert.equal(response.status, 200, 'Milvus ' + route)
  const json = await response.json(); assert.equal(json.code, 0, 'Milvus ' + route)
  return json.data
}
async function storedVersion() {
  return vector('/entities/query', { filter: 'version_id == "' + versionId + '"', outputFields: ['id'], consistencyLevel: 'Strong', limit: 100 })
}
async function createSession(incidentId, expectedVersion, retryOf) {
  const session = await api('/incidents/' + incidentId + '/diagnoses', 'POST', { expectedVersion, ...(retryOf ? { retryOf } : {}) }, 202,
    authorization, { 'Idempotency-Key': randomUUID() })
  sessionIds.add(session.sessionId)
  return session
}
async function finished(id) {
  return poll(() => api('/diagnoses/' + id), session => terminal(session.status), '诊断进入终态')
}
async function openDiagnosis(page) {
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill(password)
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('button', { name: title, exact: true }).click()
  await page.getByRole('button', { name: 'AI 诊断', exact: true }).click()
  await page.getByRole('heading', { name: '诊断前上下文', exact: true }).waitFor()
}
try {
  for (const port of [18090, 18091, 15177, 18199]) await assertPortFree(port)
  assert.equal((await vector('/collections/has')).has, false, '随机集合应尚不存在')
  ownsCollection = true
  console.log('开始真实诊断验收：启动隔离端口应用，保持企业微信与外部 API 关闭。')
  await startApp(18090)
  const capabilities = await api('/knowledge/retrieval-capabilities')
  assert.equal(capabilities.embeddingModel, 'qwen3-embedding:0.6b'); assert.equal(capabilities.dimension, 1024)
  assert.equal(capabilities.collection, collection)
  const accepted = await api('/knowledge/documents', 'POST', { title: 'HikariPool 人工排查手册 ' + runId,
    docType: 'RUNBOOK', service, environment: 'dev', visibility: 'SCOPE', filename: 'diagnosis-real.md', content: source }, 202)
  docId = accepted.docId; versionId = accepted.versionId
  let doc = await poll(() => api('/knowledge/documents/' + docId), value => value.versions[0].status === 'CHUNKED', '知识切片')
  doc = await api('/knowledge/documents/' + docId + '/publish', 'POST', { versionId, expectedVersion: doc.version })
  const index = await api('/knowledge/documents/' + docId + '/vector-index', 'POST', { versionId, expectedVersion: doc.version }, 202)
  const indexed = await poll(() => api('/knowledge/vector-indexes/' + index.indexId), value => ['READY', 'FAILED'].includes(value.status), '真实向量索引')
  assert.equal(indexed.status, 'READY', '真实索引失败：' + indexed.errorCode)
  console.log('真实知识索引 READY；投递签名告警并等待 Incident 聚合。')
  const now = new Date().toISOString()
  const body = JSON.stringify({ sourceEventId: 'diagnosis-' + runId, status: 'FIRING', severity: 'P1', title,
    alertName: 'HIKARIPOOL_WAITING', service, environment: 'dev', cluster: 'diagnosis-real', namespace: runId,
    instance: 'local-real', startsAt: now, occurredAt: now })
  const nonce = randomUUID(), timestamp = new Date().toISOString()
  const delivery = await fetch(base + '/api/v1/alerts/webhook/generic-demo', { method: 'POST', body,
    signal: AbortSignal.timeout(10000), headers: { 'Content-Type': 'application/json', 'X-OnCall-Timestamp': timestamp,
      'X-OnCall-Nonce': nonce, 'X-OnCall-Signature': signature(secret, timestamp, nonce, body) } })
  assert.equal(delivery.status, 202)
  const incident = await poll(async () => (await api('/incidents?service=' + service)).items[0], Boolean, 'Incident 聚合')
  const preview = await api('/incidents/' + incident.incidentId + '/diagnosis-preview')
  assert.equal(preview.totalAlerts, 1); assert.equal(preview.includedAlerts, 1)
  assert.equal(preview.incident.version, incident.version)
  frontend = start(process.execPath, ['node_modules/vite/bin/vite.js', '--host', '127.0.0.1', '--port', '15177', '--strictPort'],
    { ...environment, ONCALL_BACKEND_URL: base }, join(root, 'oncall-web'))
  await ready(web, frontend)
  const { chromium, expect } = await import('../oncall-web/node_modules/@playwright/test/index.mjs')
  browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage()
  let browserPosts = 0, streams = 0
  page.on('request', request => {
    const url = new URL(request.url())
    if (request.method() === 'POST' && url.pathname.endsWith('/diagnoses')) browserPosts++
    if (request.method() === 'GET' && /\/diagnoses\/[^/]+\/events$/.test(url.pathname)) streams++
  })
  await page.goto(web); await openDiagnosis(page)
  const createdResponse = page.waitForResponse(response => response.request().method() === 'POST' && new URL(response.url()).pathname.endsWith('/diagnoses'))
  await page.getByRole('button', { name: '开始诊断', exact: true }).click()
  const creation = await createdResponse
  assert.equal(creation.status(), 202)
  const created = (await creation.json()).data; sessionIds.add(created.sessionId)
  const creationKey = creation.request().headers()['idempotency-key']
  assert.ok(creationKey)
  const sameBody = creation.request().postDataJSON()
  const repeated = await Promise.all(Array.from({ length: 4 }, () => api('/incidents/' + incident.incidentId + '/diagnoses', 'POST', sameBody, 202,
    authorization, { 'Idempotency-Key': creationKey })))
  assert.ok(repeated.every(value => value.sessionId === created.sessionId))
  const complete = await finished(created.sessionId)
  assert.equal(complete.status, 'PARTIAL', '真实 LLM 诊断未返回证据不足：' + complete.errorCode)
  assert.equal(complete.errorCode, 'DIAGNOSIS_EVIDENCE_INSUFFICIENT')
  assert.equal(complete.model, 'qwen3:1.7b'); assert.equal(complete.provider, 'LOCAL')
  assert.ok(complete.promptVersion); assert.equal(complete.snapshot.incident.version, preview.incident.version)
  assert.equal(complete.snapshot.includedAlerts, 1)
  assert.equal(complete.report.confirmedFacts.length, 0)
  assert.ok(complete.report.missingEvidence.length > 0)
  const authorizedChunks = new Set(complete.evidence.map(value => value.chunkId))
  for (const cause of complete.report.possibleCauses) {
    assert.equal(cause.confidence, 'LOW')
    assert.deepEqual(cause.evidenceIds, [])
  }
  for (const source of complete.report.knowledgeSources) {
    assert.equal(source.documentId, docId); assert.equal(source.versionId, versionId)
    assert.ok(authorizedChunks.has(source.chunkId)); assert.ok(source.startLine >= 1 && source.endLine >= source.startLine)
  }
  await expect(page.getByText('诊断摘要', { exact: true })).toBeVisible({ timeout: 30000 })
  await expect(page.getByText(complete.report.summary, { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '有帮助', exact: true }).click()
  await expect(page.getByRole('button', { name: '有帮助', exact: true })).toHaveAttribute('aria-pressed', 'true')
  await mkdir(join(root, '.local/diagnosis-validation'), { recursive: true })
  await page.screenshot({ path: join(root, '.local/diagnosis-validation/report.png'), fullPage: true })
  await page.reload(); await openDiagnosis(page)
  await expect(page.getByText(complete.report.summary, { exact: true })).toBeVisible()
  assert.equal(browserPosts, 1, '刷新历史与 SSE 断连不应新建诊断')
  assert.ok(streams > 0, '浏览器应订阅真实 SSE 阶段进度')
  assert.equal((await api('/incidents/' + incident.incidentId + '/diagnoses')).length, 1)
  assert.equal((await api('/diagnoses/' + created.sessionId)).feedback, 'HELPFUL')
  for (const path of ['/incidents/' + incident.incidentId + '/diagnosis-preview', '/incidents/' + incident.incidentId + '/diagnoses',
    '/diagnoses/' + created.sessionId, '/diagnoses/' + created.sessionId + '/events']) await api(path, 'GET', undefined, 403, operatorAuth)
  const sse = await fetch(base + '/api/v1/diagnoses/' + created.sessionId + '/events', { headers: { Authorization: authorization }, signal: AbortSignal.timeout(10000) })
  assert.equal(sse.status, 200); const events = await sse.text()
  assert.match(events, /event:\s*progress/); assert.match(events, /PARTIAL/)
  const cursor = Math.max(...[...events.matchAll(/^id:\s*(\d+)/gm)].map(match => Number(match[1])))
  const replay = await fetch(base + '/api/v1/diagnoses/' + created.sessionId + '/events?after=' + cursor,
    { headers: { Authorization: authorization, 'Last-Event-ID': String(cursor) }, signal: AbortSignal.timeout(10000) })
  assert.equal(replay.status, 200); assert.doesNotMatch(await replay.text(), /^id:/m)
  console.log('真实浏览器报告、SSE、幂等、刷新历史和越权隔离通过；开始本地端点离线故障实验。')
  await browser.close(); browser = undefined
  await stop(frontend); frontend = undefined
  await stop(app); app = undefined
  // Same real model profile, deliberately unavailable loopback transport. The real Ollama is untouched.
  await startApp(18091, { ONCALL_LOCAL_LLM_ENDPOINT: 'http://127.0.0.1:18199/v1/chat/completions' })
  const failed = await finished((await createSession(incident.incidentId, preview.incident.version)).sessionId)
  assert.equal(failed.status, 'FAILED'); assert.equal(failed.errorCode, 'LLM_UNAVAILABLE')
  const retry = await finished((await createSession(incident.incidentId, preview.incident.version, failed.sessionId)).sessionId)
  assert.equal(retry.status, 'FAILED'); assert.equal(retry.retryOf, failed.sessionId)
  assert.equal(retry.attempt, 2); assert.notEqual(retry.sessionId, failed.sessionId)
  assert.equal((await api('/diagnoses/' + failed.sessionId)).errorCode, 'LLM_UNAVAILABLE')
  doc = await api('/knowledge/documents/' + docId)
  await api('/knowledge/documents/' + docId + '?expectedVersion=' + doc.version, 'DELETE', undefined, 202)
  docId = undefined
  const withdrawn = await api('/diagnoses/' + complete.sessionId)
  assert.equal(withdrawn.report, null); assert.deepEqual(withdrawn.evidence, [])
  assert.equal(withdrawn.evidenceCurrent, false); assert.equal(withdrawn.errorCode, 'DIAGNOSIS_EVIDENCE_REVOKED')
  await poll(storedVersion, entries => entries.length === 0, '撤回知识向量补偿')
  const partial = await finished((await createSession(incident.incidentId, preview.incident.version)).sessionId)
  assert.equal(partial.status, 'PARTIAL'); assert.equal(partial.errorCode, 'DIAGNOSIS_KNOWLEDGE_INSUFFICIENT')
  assert.equal(partial.report.possibleCauses.length, 0)
  assert.equal(partial.report.knowledgeSources.length, 0)
  report = { kind: 'REAL_MYSQL_MILVUS_OLLAMA_BROWSER_DIAGNOSIS', validatedAt: new Date().toISOString(), runId,
    incidentId: incident.incidentId, sessionId: complete.sessionId, realMySql: true, realMilvus: true,
    realEmbedding: true, realLlm: true, realBrowser: true, model: complete.model, provider: complete.provider,
    promptVersion: complete.promptVersion, snapshotSaved: true, runbookOnlyPartial: true, authorizedCanonicalCitations: true,
    browserSseRequests: streams, browserDiagnosisPosts: browserPosts, concurrentIdempotentRequests: 4,
    historyAfterRefresh: true, feedbackSaved: true, sseCursorReplay: true, unauthorizedScopeDenied: true,
    localUnavailableEndpointFailure: true, originalModelServiceStopped: false, retryNewSession: true,
    originalFailureRetained: true, withdrawnKnowledgeReportHidden: true, noEvidencePartial: true,
    testDocumentDeleted: true, externalApiCalled: false, wecomEnabled: false, modelQualityEvaluated: false }
} finally {
  const errors = []
  if (browser) try { await browser.close() } catch { errors.push('浏览器关闭') }
  if (app && app.exitCode === null) {
    for (const id of sessionIds) try {
      const session = await api('/diagnoses/' + id)
      if (!terminal(session.status)) await api('/diagnoses/' + id + '/cancel', 'POST')
    } catch { errors.push('本次诊断任务终止') }
    if (docId) try {
      const doc = await api('/knowledge/documents/' + docId)
      await api('/knowledge/documents/' + docId + '?expectedVersion=' + doc.version, 'DELETE', undefined, 202)
      if (versionId && (await vector('/collections/has')).has) await poll(storedVersion, entries => entries.length === 0, '失败清理向量')
    } catch { errors.push('本次知识文档清理') }
  } else if (docId) errors.push('应用未就绪，测试文档需人工核对')
  for (const child of [...children]) try { await stop(child) } catch { errors.push('本次测试子进程关闭') }
  if (ownsCollection) try {
    assert.match(collection, /^diagnosis_smoke_[a-f0-9]{32}$/)
    if ((await vector('/collections/has')).has) await vector('/collections/drop')
  } catch { errors.push('本次随机集合删除') }
  if (errors.length) throw Error('真实诊断验收清理未完成：' + errors.join('、'))
}
await mkdir(join(root, 'docs/verification'), { recursive: true })
await writeFile(join(root, 'docs/verification/diagnosis-real-smoke.json'), JSON.stringify({ ...report, cleanupComplete: true,
  retainedIncidentAndDiagnosisHistory: true }, null, 2) + '\n')
console.log('真实诊断全链路验收通过：浏览器、MySQL、Milvus、本地模型、SSE、幂等、权限、离线失败重试与撤回引用；测试资源已清理。')
