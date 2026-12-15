import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { createServer } from 'node:net'
import { randomBytes, randomUUID, createHash } from 'node:crypto'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { signature } from './demo-alert.mjs'

// All alerts and database writes are isolated in this run's H2 file. Never read .env.
const root = fileURLToPath(new URL('..', import.meta.url))
const runId = randomUUID().replaceAll('-', '')
const runtime = join(root, '.local/tool-evidence-real', runId)
const jar = join(root, 'alert-service/.build-tools/alert-service-0.1.0-SNAPSHOT-exec.jar')
const base = 'http://127.0.0.1:18096', web = 'http://127.0.0.1:15178'
const milvus = 'http://127.0.0.1:19530/v2/vectordb'
const service = 'oncall-alert-service', environmentName = 'dev'
const collection = 'tool_evidence_real_' + runId
const title = 'JVM 堆内存与健康人工排查 ' + runId
const password = randomBytes(24).toString('hex'), operatorPassword = randomBytes(24).toString('hex')
const secret = randomBytes(32).toString('hex')
const auth = 'Basic ' + Buffer.from('admin:' + password).toString('base64')
const operatorAuth = 'Basic ' + Buffer.from('operator:' + operatorPassword).toString('base64')
const inherited = Object.fromEntries(Object.entries(process.env).filter(([key]) => !/^(ONCALL_|SPRING_)/.test(key)))
const environment = {
  ...inherited, ...(process.env.JAVA_HOME ? { JAVA_HOME: process.env.JAVA_HOME } : {}), SERVER_PORT: '18096', SPRING_APPLICATION_NAME: service,
  SPRING_PROFILES_ACTIVE: 'local', SPRING_DATASOURCE_URL: 'jdbc:h2:file:' + join(runtime, 'db').replaceAll('\\', '/') + ';MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE',
  SPRING_DATASOURCE_USERNAME: 'sa', SPRING_DATASOURCE_PASSWORD: '',
  ONCALL_ADMIN_PASSWORD: password, ONCALL_OPERATOR_PASSWORD: operatorPassword, ONCALL_WEBHOOK_SECRET: secret,
  ONCALL_SCOPE_SERVICES: 'order-service', ONCALL_SCOPE_ENVIRONMENTS: 'dev',
  ONCALL_MESSAGING_MODE: 'local', ONCALL_WORKER_ENABLED: 'true', ONCALL_NOTIFICATION_ENABLED: 'false',
  ONCALL_KNOWLEDGE_WORKER_ENABLED: 'true', ONCALL_VECTOR_ENABLED: 'true', ONCALL_VECTOR_WORKER_ENABLED: 'true',
  ONCALL_DIAGNOSIS_WORKER_ENABLED: 'true', ONCALL_TOOLS_ENABLED: 'true', ONCALL_TOOLS_SELF_ENVIRONMENT: 'dev',
  ONCALL_EMBEDDING_PROVIDER: 'LOCAL', ONCALL_LOCAL_EMBEDDING_ENDPOINT: 'http://127.0.0.1:11434/v1/embeddings',
  ONCALL_LOCAL_EMBEDDING_MODEL: 'qwen3-embedding:0.6b', ONCALL_LOCAL_EMBEDDING_DIMENSION: '1024',
  ONCALL_LOCAL_EMBEDDING_REVISION: 'ollama-qwen3-embedding-0.6b-v1', ONCALL_LOCAL_EMBEDDING_COLLECTION: collection,
  ONCALL_MILVUS_ENDPOINT: 'http://127.0.0.1:19530', ONCALL_MILVUS_TOKEN: '',
  ONCALL_LLM_ENABLED: 'true', ONCALL_LLM_PROVIDER: 'LOCAL', ONCALL_LOCAL_LLM_MODEL: 'qwen3:1.7b',
  ONCALL_LOCAL_LLM_ENDPOINT: 'http://127.0.0.1:11434/v1/chat/completions', ONCALL_LLM_TIMEOUT_SECONDS: '120',
  ONCALL_LLM_MAX_OUTPUT_TOKENS: '1536',
}
const children = new Set(), logs = new Map(), sessions = new Set()
let app, frontend, browser, documentId, versionId, ownsCollection = false, result
const delay = ms => new Promise(resolve => setTimeout(resolve, ms))
const terminal = status => ['COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED'].includes(status)
function start(command, args, env, cwd = root) {
  const child = spawn(command, args, { cwd, env, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
  children.add(child); logs.set(child, '')
  child.on('error', error => { child.startError = error })
  for (const stream of [child.stdout, child.stderr]) stream.on('data', bytes => logs.set(child, (logs.get(child) + bytes).slice(-20000)))
  return child
}
function safeLog(child) {
  let value = logs.get(child) ?? ''
  for (const [key, secretValue] of Object.entries(environment)) if (/PASSWORD|SECRET|TOKEN|KEY/i.test(key) && secretValue) value = value.replaceAll(secretValue, '[REDACTED]')
  return value
}
async function stop(child) {
  if (!child || child.exitCode !== null || !child.pid) return
  const ended = once(child, 'exit'); child.kill()
  let timer
  try { await Promise.race([ended, new Promise((_, reject) => { timer = setTimeout(() => reject(Error('测试子进程退出超时')), 15000) })]) }
  finally { clearTimeout(timer) }
  children.delete(child)
}
async function free(port) {
  const probe = createServer(); probe.listen(port, '127.0.0.1'); await once(probe, 'listening')
  await new Promise(resolve => probe.close(resolve))
}
async function poll(action, predicate, label, timeout = 170000) {
  const until = Date.now() + timeout
  while (Date.now() < until) { const value = await action(); if (predicate(value)) return value; await delay(500) }
  throw Error('超时：' + label)
}
async function ready(url, child) {
  await poll(async () => {
    if (child.startError) throw child.startError
    if (child.exitCode !== null) throw Error('隔离服务提前退出：' + safeLog(child))
    try { return (await fetch(url, { signal: AbortSignal.timeout(3000) })).ok } catch { return false }
  }, Boolean, '隔离测试服务启动', 60000)
}
async function api(path, method = 'GET', body, expectedStatus = 200, authorization = auth, extraHeaders = {}) {
  const response = await fetch(base + '/api/v1' + path, { method, redirect: 'error', signal: AbortSignal.timeout(20000),
    headers: { Authorization: authorization, 'Content-Type': 'application/json', 'X-OnCall-Client': 'web', ...extraHeaders },
    body: body === undefined ? undefined : JSON.stringify(body) })
  assert.equal(response.status, expectedStatus, method + ' ' + path)
  return (await response.json()).data
}
async function vector(route, body = {}) {
  const response = await fetch(milvus + route, { method: 'POST', redirect: 'error', signal: AbortSignal.timeout(15000),
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ collectionName: collection, ...body }) })
  assert.equal(response.status, 200, 'Milvus ' + route)
  const value = await response.json(); assert.equal(value.code, 0, 'Milvus ' + route)
  return value.data
}
async function remainingVectors() {
  return vector('/entities/query', { filter: 'version_id == "' + versionId + '"', consistencyLevel: 'Strong', outputFields: ['id'], limit: 100 })
}
async function open(page) {
  await page.getByLabel('用户名', { exact: true }).fill('admin'); await page.getByLabel('密码', { exact: true }).fill(password)
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('button', { name: title, exact: true }).click()
  await page.getByRole('button', { name: 'AI 诊断', exact: true }).click()
  await page.getByRole('heading', { name: '诊断前上下文', exact: true }).waitFor()
}
function assertWindow(value) {
  assert.ok(Date.parse(value.queryStartAt) < Date.parse(value.queryEndAt))
  assert.ok(Date.parse(value.queryEndAt) - Date.parse(value.queryStartAt) <= 30 * 60000)
}
await mkdir(runtime, { recursive: true })
try {
  await free(18096); await free(15178)
  const jarSha256 = createHash('sha256').update(await readFile(jar)).digest('hex')
  assert.ok(environment.SPRING_DATASOURCE_URL.startsWith('jdbc:h2:file:'))
  assert.equal(environment.ONCALL_NOTIFICATION_ENABLED, 'false'); assert.equal(environment.ONCALL_MESSAGING_MODE, 'local')
  assert.equal((await vector('/collections/has')).has, false); ownsCollection = true
  console.log('开始独立 H2 真实工具验收：不读取 .env，不访问生产应用、MySQL 或企业微信。')
  app = start(join(environment.JAVA_HOME, 'bin/java.exe'), ['-jar', jar], environment)
  await ready(base + '/actuator/health', app)
  const targetRequest = { service, environment: environmentName, displayName: '本轮隔离应用自身', enabled: true, provider: 'SELF', metricsUrl: null,
    tracesUrl: null, logsUrl: null, healthUrl: base + '/actuator/health', externalServiceName: null, logLabel: null, expectedVersion: null }
  const target = await api('/tool-targets', 'POST', targetRequest)
  assert.equal(target.provider, 'SELF'); assert.equal(target.service, service)
  const accepted = await api('/knowledge/documents', 'POST', { title: 'JVM 健康与堆内存人工排查手册 ' + runId, docType: 'RUNBOOK', service,
    environment: environmentName, visibility: 'SCOPE', filename: 'self-jvm-runbook.md', content: '# JVM 堆内存与健康人工排查\n本地 JVM 的堆内存观测值仅表示当前快照，不能据此断言过去十分钟的峰值或趋势。\n健康接口当前 UP 表示当前目标可用，不代表告警发生时健康。\n构建版本和启动时间是部署配置证据，不能直接证明近期发布导致故障。\n人工结合实时堆内存、健康状态、版本和原始日志核查，尚未确认根因。' }, 202)
  documentId = accepted.docId; versionId = accepted.versionId
  let doc = await poll(() => api('/knowledge/documents/' + documentId), value => value.versions[0].status === 'CHUNKED', '真实手册切片')
  doc = await api('/knowledge/documents/' + documentId + '/publish', 'POST', { versionId, expectedVersion: doc.version })
  const index = await api('/knowledge/documents/' + documentId + '/vector-index', 'POST', { versionId, expectedVersion: doc.version }, 202)
  const indexed = await poll(() => api('/knowledge/vector-indexes/' + index.indexId), value => ['READY', 'FAILED'].includes(value.status), '真实 Embedding 与 Milvus 索引')
  assert.equal(indexed.status, 'READY', '索引失败：' + indexed.errorCode); assert.equal(indexed.dimension, 1024)
  const now = new Date().toISOString(), nonce = randomUUID()
  const body = JSON.stringify({ sourceEventId: 'tools-' + runId, status: 'FIRING', severity: 'P2', title, alertName: 'JVM_HEAP_REVIEW', service,
    environment: environmentName, cluster: 'isolated-h2', namespace: runId, instance: 'isolated-app', startsAt: now, occurredAt: now })
  const delivered = await fetch(base + '/api/v1/alerts/webhook/generic-demo', { method: 'POST', signal: AbortSignal.timeout(10000), body,
    headers: { 'Content-Type': 'application/json', 'X-OnCall-Timestamp': now, 'X-OnCall-Nonce': nonce, 'X-OnCall-Signature': signature(secret, now, nonce, body) } })
  assert.equal(delivered.status, 202)
  const incident = await poll(async () => (await api('/incidents?service=' + service)).items[0], Boolean, 'H2 事件聚合')
  frontend = start(process.execPath, ['node_modules/vite/bin/vite.js', '--host', '127.0.0.1', '--port', '15178', '--strictPort'],
    { ...environment, ONCALL_BACKEND_URL: base }, join(root, 'oncall-web'))
  await ready(web, frontend)
  const { chromium, expect } = await import('../oncall-web/node_modules/@playwright/test/index.mjs')
  browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage()
  let browserPosts = 0, sseRequests = 0
  page.on('request', request => {
    const path = new URL(request.url()).pathname
    if (request.method() === 'POST' && path.endsWith('/diagnoses')) browserPosts++
    if (request.method() === 'GET' && /\/diagnoses\/[^/]+\/events$/.test(path)) sseRequests++
  })
  await page.goto(web); await open(page)
  const creation = page.waitForResponse(response => response.request().method() === 'POST' && new URL(response.url()).pathname.endsWith('/diagnoses'))
  await page.getByRole('button', { name: '开始诊断', exact: true }).click()
  const response = await creation; assert.equal(response.status(), 202)
  const session = (await response.json()).data; sessions.add(session.sessionId)
  const complete = await poll(() => api('/diagnoses/' + session.sessionId), value => terminal(value.status), '真实工具诊断')
  assert.ok(['COMPLETED', 'PARTIAL'].includes(complete.status), '真实诊断失败：' + complete.errorCode)
  assert.ok(complete.report, '诊断必须包含经过校验的结构化报告')
  assert.equal(complete.provider, 'LOCAL'); assert.equal(complete.model, 'qwen3:1.7b')
  assert.equal(complete.promptVersion, 'incident-readonly-evidence-v1')
  const calls = await api('/diagnoses/' + session.sessionId + '/tool-calls')
  const evidence = await api('/diagnoses/' + session.sessionId + '/evidence')
  assert.equal(calls.length, 6)
  assert.deepEqual(calls.map(call => call.tool).sort(), ['query_metrics', 'query_traces', 'search_logs', 'health_check', 'get_deployment', 'search_knowledge'].sort())
  const byTool = Object.fromEntries(calls.map(call => [call.tool, call]))
  for (const call of calls) { assert.ok(call.current); assertWindow(call); assert.ok(call.durationMs >= 0) }
  assert.equal(byTool.query_metrics.status, 'PARTIAL'); assert.equal(byTool.query_metrics.errorCode, 'CURRENT_SNAPSHOT_ONLY')
  assert.equal(byTool.query_metrics.origin, 'REAL_LOCAL')
  const heap = byTool.query_metrics.observations.find(value => value.name === 'HEAP_USED_BYTES')
  assert.ok(heap && Number(heap.value) > 0); assert.equal(heap.unit, 'bytes'); assert.ok(Date.parse(heap.observedAt))
  assert.equal(byTool.health_check.status, 'SUCCESS'); assert.equal(byTool.health_check.observations.find(value => value.name === 'health_status')?.value, 'UP')
  assert.equal(byTool.get_deployment.status, 'SUCCESS')
  assert.ok(byTool.get_deployment.observations.find(value => value.name === 'application_version')?.value)
  assert.ok(byTool.get_deployment.observations.find(value => value.name === 'process_started_at')?.value)
  assert.equal(byTool.query_traces.status, 'NOT_CONFIGURED'); assert.deepEqual(byTool.query_traces.observations, [])
  assert.equal(byTool.search_logs.status, 'NOT_CONFIGURED'); assert.deepEqual(byTool.search_logs.observations, [])
  assert.equal(byTool.search_knowledge.status, 'SUCCESS')
  const sources = new Set(evidence.map(value => value.sourceType))
  for (const type of ['KB_REFERENCE', 'METRIC_OBSERVATION', 'HEALTH_RESULT', 'DEPLOYMENT_INFO']) assert.ok(sources.has(type), '缺少统一来源 ' + type)
  const live = evidence.filter(value => value.sourceType !== 'KB_REFERENCE')
  assert.equal(live.length, 3)
  for (const item of evidence) { assert.ok(item.current); assert.equal(item.origin, 'REAL_LOCAL'); assertWindow(item); assert.match(item.resultHash, /^[a-f0-9]{64}$/) }
  assert.deepEqual([...complete.report.toolInputEvidenceIds].sort(), live.map(value => value.evidenceId).sort())
  for (const source of complete.report.toolSources ?? []) {
    const original = live.find(value => value.evidenceId === source.evidenceId)
    assert.ok(original, '模型工具引用必须来自本次三个真实工具输入')
    for (const key of ['toolCallId', 'sourceType', 'origin', 'summary', 'queryStartAt', 'queryEndAt', 'observedAt']) assert.equal(source[key], original[key])
  }
  for (const source of complete.report.knowledgeSources) {
    assert.equal(source.documentId, documentId); assert.equal(source.versionId, versionId)
  }
  const allowedIds = new Set([...live.map(value => value.evidenceId), ...complete.evidence.map(value => value.chunkId)])
  for (const cause of complete.report.possibleCauses) assert.ok(cause.evidenceIds.every(id => allowedIds.has(id)))
  const panel = page.getByRole('region', { name: '只读工具证据' })
  await expect(panel.getByText('查询服务指标', { exact: true })).toBeVisible({ timeout: 30000 })
  await expect(panel.getByText('真实本地数据', { exact: true }).first()).toBeVisible()
  await expect(panel.getByText('未配置', { exact: true })).toHaveCount(2)
  await expect(page.getByText(complete.report.summary, { exact: true })).toBeVisible({ timeout: 30000 })
  await panel.getByText('查询服务指标', { exact: true }).scrollIntoViewIfNeeded()
  await page.screenshot({ path: join(runtime, 'tool-evidence.png'), fullPage: true })
  await page.reload(); await open(page)
  await expect(page.getByText(complete.report.summary, { exact: true })).toBeVisible()
  assert.equal(browserPosts, 1); assert.ok(sseRequests > 0)
  for (const path of ['/diagnoses/' + session.sessionId + '/tool-calls', '/diagnoses/' + session.sessionId + '/evidence']) await api(path, 'GET', undefined, 403, operatorAuth)
  const events = await fetch(base + '/api/v1/diagnoses/' + session.sessionId + '/events', { headers: { Authorization: auth }, signal: AbortSignal.timeout(10000) })
  assert.equal(events.status, 200); const stages = await events.text()
  for (const tool of Object.keys(byTool)) assert.ok(stages.includes('TOOL_' + tool.toUpperCase() + '_'), '缺少工具阶段事件 ' + tool)
  console.log('H2 + 真实 SELF JVM/健康/版本、Embedding/Milvus、本地 LLM 与浏览器展示通过，验证禁用目标后撤回引用。')
  const disabled = await api('/tool-targets', 'POST', { ...targetRequest, enabled: false, expectedVersion: target.version })
  assert.equal(disabled.enabled, false); assert.ok(disabled.version > target.version)
  const revoked = await api('/diagnoses/' + session.sessionId)
  assert.equal(revoked.report, null); assert.equal(revoked.evidenceCurrent, false); assert.equal(revoked.errorCode, 'DIAGNOSIS_EVIDENCE_REVOKED')
  const revokedEvidence = await api('/diagnoses/' + session.sessionId + '/evidence')
  for (const item of revokedEvidence.filter(value => value.sourceType !== 'KB_REFERENCE')) {
    assert.equal(item.current, false); assert.equal(item.summary, null); assert.deepEqual(item.observations, [])
  }
  assert.ok(revokedEvidence.filter(value => value.sourceType === 'KB_REFERENCE').every(value => value.current))
  const revokedCalls = await api('/diagnoses/' + session.sessionId + '/tool-calls')
  for (const item of revokedCalls.filter(value => value.tool !== 'search_knowledge')) { assert.equal(item.current, false); assert.equal(item.summary, null); assert.deepEqual(item.observations, []) }
  await page.getByRole('button', { name: '刷新诊断', exact: true }).click()
  await expect(page.getByText(complete.report.summary, { exact: true })).toHaveCount(0)
  await expect(page.getByText(/本次诊断输入证据已撤回.*原报告已停止展示/)).toBeVisible()
  result = { kind: 'ISOLATED_H2_REAL_SELF_TOOLS_EMBEDDING_MILVUS_LLM_BROWSER', validatedAt: new Date().toISOString(), runId, jarSha256,
    database: 'ISOLATED_H2_FILE', productionMySqlTouched: false, productionPort8080Touched: false,
    realSelf: true, realEmbedding: true, realMilvus: true, realLlm: true, realBrowser: true,
    realPrometheus: false, realSkyWalking: false, realLoki: false, notificationEnabled: false, wecomCalled: false, externalApiCalled: false,
    incidentId: incident.incidentId, sessionId: session.sessionId, promptVersion: complete.promptVersion, diagnosisStatus: complete.status,
    toolCalls: calls.map(({ tool, status, errorCode, origin, sourceType, durationMs, queryStartAt, queryEndAt }) => ({ tool, status, errorCode, origin, sourceType, durationMs, queryStartAt, queryEndAt })),
    evidenceSourceTypes: [...sources].sort(), realLiveInputCount: live.length, modelCitedLiveToolCount: complete.report.toolSources?.length ?? 0,
    currentSnapshotOnly: true, healthUp: true, buildVersionKnown: true, notConfiguredTraceAndLogs: true,
    canonicalReferences: true, scopeDenied: true, targetDisableRedactsEvidenceAndReport: true, knowledgeReferenceRemainsAuthorized: true,
    browserDiagnosisPosts: browserPosts, browserSseRequests: sseRequests, historyAfterRefresh: true, auditDatabaseRetained: true, modelQualityEvaluated: false }
} finally {
  const failures = []
  if (browser) try { await browser.close() } catch { failures.push('浏览器关闭') }
  if (app && app.exitCode === null) {
    for (const id of sessions) try { const session = await api('/diagnoses/' + id); if (!terminal(session.status)) await api('/diagnoses/' + id + '/cancel', 'POST') } catch { failures.push('本次诊断任务取消') }
    if (documentId) try {
      const doc = await api('/knowledge/documents/' + documentId)
      await api('/knowledge/documents/' + documentId + '?expectedVersion=' + doc.version, 'DELETE', undefined, 202)
      if (versionId && (await vector('/collections/has')).has) await poll(remainingVectors, values => values.length === 0, '本轮知识向量删除')
    } catch { failures.push('本轮知识文档清理') }
  } else if (documentId) failures.push('应用已退出，本轮 H2 文档未清理')
  for (const child of [...children]) try { await stop(child) } catch { failures.push('本轮测试子进程关闭') }
  if (ownsCollection) try { assert.match(collection, /^tool_evidence_real_[a-f0-9]{32}$/); if ((await vector('/collections/has')).has) await vector('/collections/drop') } catch { failures.push('本轮随机 Milvus 集合删除') }
  if (failures.length) throw Error('工具真实验收清理未完成：' + failures.join('、'))
}
await mkdir(join(root, 'docs/verification'), { recursive: true })
await writeFile(join(root, 'docs/verification/tool-evidence-real-smoke.json'), JSON.stringify({ ...result, cleanupComplete: true }, null, 2) + '\n')
console.log('独立 H2 工具证据真实验收通过：SELF 观测、健康、构建版本、知识索引、LLM、浏览器与撤回权限；未调用生产 MySQL、企业微信或外部监控。')