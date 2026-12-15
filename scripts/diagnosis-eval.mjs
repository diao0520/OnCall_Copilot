import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { createServer as createPortProbe } from 'node:net'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { createHash, randomBytes, randomUUID } from 'node:crypto'
import { join, resolve, relative, isAbsolute, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import { signature } from './demo-alert.mjs'
import { validateDataset, gradeCase, summarize } from './lib/diagnosis-eval.mjs'

// All cases are synthetic. Only loopback model/vector services are contacted.
const root = fileURLToPath(new URL('..', import.meta.url))
const runId = randomUUID().replaceAll('-', '')
const evaluationStartedAt = new Date().toISOString()
const runtime = join(root, '.local/diagnosis-eval', runId)
const datasetPath = join(root, 'docs/evals/diagnosis-cases.v1.json')
const preflightErrors = []
let datasetBytes = Buffer.alloc(0), dataset = { datasetVersion: null, cases: [] }
try {
  datasetBytes = await readFile(datasetPath)
  dataset = validateDataset(JSON.parse(datasetBytes.toString('utf8')))
} catch { preflightErrors.push('固定评测集读取或校验失败') }
const base = 'http://127.0.0.1:18092'
const milvus = 'http://127.0.0.1:19530/v2/vectordb'
const collection = 'diagnosis_eval_' + runId
const jar = resolve(root, process.env.ONCALL_EVAL_APP_JAR ?? 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar')
let reportDirectory = resolve(root, process.env.ONCALL_EVAL_REPORT_DIR ?? 'docs/evals/results')
const relativeOutput = relative(root, reportDirectory)
if (relativeOutput === '..' || relativeOutput.startsWith('..' + sep) || isAbsolute(relativeOutput)) {
  preflightErrors.push('评测输出目录必须位于项目内')
  reportDirectory = join(root, 'docs/evals/results')
}
const model = 'qwen3:1.7b', embedding = 'qwen3-embedding:0.6b'
const generationConfiguration = { temperature: 0, maxOutputTokens: 1536, timeoutSeconds: 120 }
const retrievalConfiguration = { strategy: 'HYBRID', allowFallback: true, limit: 4 }
const password = randomBytes(24).toString('hex'), operatorPassword = randomBytes(24).toString('hex')
const secret = randomBytes(32).toString('hex')
const adminAuth = 'Basic ' + Buffer.from('admin:' + password).toString('base64')
const operatorAuth = 'Basic ' + Buffer.from('operator:' + operatorPassword).toString('base64')
const terminal = status => ['COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED'].includes(status)
const hash = bytes => createHash('sha256').update(bytes).digest('hex')
const provenance = {}
for (const [key, path] of Object.entries({ appJarSha256: jar, graderSha256: join(root, 'scripts/lib/diagnosis-eval.mjs'), runnerSha256: fileURLToPath(import.meta.url) })) {
  try { provenance[key] = hash(await readFile(path)) }
  catch { provenance[key] = null; preflightErrors.push(key + ' 对应文件不存在或不可读取') }
}
const services = new Map(dataset.cases.map((item, index) => [item.id, 'eval-' + runId + '-' + index]))
const results = [], documents = [], activeSessions = new Set()
let app, log = '', ownsCollection = false, proxyListening = false, fatalError = null
let requests = 0, successfulRequests = 0, readyIndexes = 0, startupError
const environment = {
  ...process.env, ...(process.env.JAVA_HOME ? { JAVA_HOME: process.env.JAVA_HOME } : {}), SERVER_PORT: '18092',
  SPRING_PROFILES_ACTIVE: 'local', SPRING_DATASOURCE_URL: 'jdbc:h2:file:' + join(runtime, 'db').replaceAll('\\', '/') + ';MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE',
  SPRING_DATASOURCE_USERNAME: 'sa', SPRING_DATASOURCE_PASSWORD: '',
  ONCALL_ADMIN_PASSWORD: password, ONCALL_OPERATOR_PASSWORD: operatorPassword, ONCALL_WEBHOOK_SECRET: secret,
  ONCALL_SCOPE_SERVICES: [...services.values()].join(','), ONCALL_SCOPE_ENVIRONMENTS: 'dev',
  ONCALL_MESSAGING_MODE: 'local', ONCALL_WORKER_ENABLED: 'true', ONCALL_NOTIFICATION_ENABLED: 'false',
  ONCALL_KNOWLEDGE_WORKER_ENABLED: 'true', ONCALL_VECTOR_ENABLED: 'true', ONCALL_VECTOR_WORKER_ENABLED: 'true',
  ONCALL_DIAGNOSIS_WORKER_ENABLED: 'true', ONCALL_TOOLS_ENABLED: 'false', ONCALL_EMBEDDING_PROVIDER: 'LOCAL',
  ONCALL_LOCAL_EMBEDDING_ENDPOINT: 'http://127.0.0.1:11434/v1/embeddings',
  ONCALL_LOCAL_EMBEDDING_MODEL: embedding, ONCALL_LOCAL_EMBEDDING_DIMENSION: '1024',
  ONCALL_LOCAL_EMBEDDING_REVISION: 'ollama-qwen3-embedding-0.6b-v1', ONCALL_LOCAL_EMBEDDING_COLLECTION: collection,
  ONCALL_MILVUS_ENDPOINT: 'http://127.0.0.1:19530', ONCALL_MILVUS_TOKEN: '',
  ONCALL_LLM_ENABLED: 'true', ONCALL_LLM_PROVIDER: 'LOCAL', ONCALL_LOCAL_LLM_MODEL: model,
  ONCALL_LOCAL_LLM_ENDPOINT: 'http://127.0.0.1:18093/v1/chat/completions',
  ONCALL_LLM_TIMEOUT_SECONDS: '120', ONCALL_LLM_MAX_OUTPUT_TOKENS: '1536',
}
for (const key of Object.keys(environment)) if (/EXTERNAL|SPRING_APPLICATION_JSON|ONCALL_DB_|ONCALL_WECOM_WEBHOOK/.test(key)) delete environment[key]
const proxy = createServer(async (req, res) => {
  try {
    if (req.method !== 'POST' || req.url !== '/v1/chat/completions') { res.writeHead(404).end(); return }
    const chunks = []; let length = 0
    for await (const chunk of req) { length += chunk.length; if (length > 1048576) throw Error('payload'); chunks.push(chunk) }
    const bytes = Buffer.concat(chunks), body = JSON.parse(bytes.toString('utf8'))
    if (body.model !== model || body.stream !== false) throw Error('unexpected model request')
    requests++
    const response = await fetch('http://127.0.0.1:11434/v1/chat/completions', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: bytes, redirect: 'error', signal: AbortSignal.timeout(125000),
    })
    const declared = Number(response.headers.get('Content-Length'))
    if (declared > 1048576) throw Error('response size')
    const responseChunks = []; let responseLength = 0
    const reader = response.body.getReader()
    try {
      while (true) {
        const chunk = await reader.read(); if (chunk.done) break
        responseLength += chunk.value.length
        if (responseLength > 1048576) throw Error('response size')
        responseChunks.push(chunk.value)
      }
    } finally { await reader.cancel().catch(() => {}); reader.releaseLock() }
    const output = Buffer.concat(responseChunks)
    if (response.ok) successfulRequests++
    res.writeHead(response.status, { 'Content-Type': 'application/json' }); res.end(output)
  } catch { if (!res.headersSent) res.writeHead(502, { 'Content-Type': 'application/json' }); res.end('{}') }
})
proxy.requestTimeout = 150000
const delay = ms => new Promise(resolve => setTimeout(resolve, ms))
async function free(port) {
  const probe = createPortProbe(); probe.listen(port, '127.0.0.1')
  await once(probe, 'listening'); await new Promise(resolve => probe.close(resolve))
}
async function poll(action, ready, label, timeout = 160000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    const value = await action(); if (ready(value)) return value
    await delay(500)
  }
  throw Error(label + '超时')
}
function safeLog() {
  let text = log
  for (const [key, value] of Object.entries(environment)) if (/PASSWORD|SECRET|TOKEN|KEY/i.test(key) && value) text = text.replaceAll(value, '[REDACTED]')
  return text
}
async function api(path, method = 'GET', body, auth = adminAuth, expectedStatus = 200, extraHeaders = {}) {
  const response = await fetch(base + '/api/v1' + path, {
    method, headers: { Authorization: auth, 'Content-Type': 'application/json', 'X-OnCall-Client': 'web', ...extraHeaders },
    body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(20000), redirect: 'error',
  })
  if (response.status !== expectedStatus) throw Error('评测 API HTTP ' + response.status + ' ' + method + ' ' + path)
  return (await response.json()).data
}
async function vector(route, body = {}) {
  const response = await fetch(milvus + route, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ collectionName: collection, ...body }), signal: AbortSignal.timeout(15000), redirect: 'error' })
  if (!response.ok) throw Error('Milvus HTTP ' + response.status)
  const result = await response.json(); if (result.code !== 0) throw Error('Milvus 操作失败')
  return result.data
}
async function upload(item, doc) {
  const accepted = await api('/knowledge/documents', 'POST', {
    title: doc.title, docType: 'RUNBOOK', service: services.get(item.id), environment: 'dev', visibility: doc.visibility,
    filename: item.id + '-' + doc.key + '.md', content: doc.content, ...(doc.effectiveTo ? { effectiveTo: doc.effectiveTo } : {}),
  }, adminAuth, 202)
  documents.push({ documentId: accepted.docId, versionId: accepted.versionId })
  let current = await poll(() => api('/knowledge/documents/' + accepted.docId), value => value.versions[0].status === 'CHUNKED', '文档切片')
  const chunks = await api('/knowledge/documents/' + accepted.docId + '/versions/' + accepted.versionId + '/chunks')
  if (doc.publish) {
    current = await api('/knowledge/documents/' + accepted.docId + '/publish', 'POST', { versionId: accepted.versionId, expectedVersion: current.version })
    const task = await api('/knowledge/documents/' + accepted.docId + '/vector-index', 'POST', { versionId: accepted.versionId, expectedVersion: current.version }, adminAuth, 202)
    const indexed = await poll(() => api('/knowledge/vector-indexes/' + task.indexId), value => ['READY', 'FAILED'].includes(value.status), '向量索引')
    if (indexed.status !== 'READY') throw Error('向量索引失败 ' + indexed.errorCode)
    readyIndexes++
  }
  return { key: doc.key, documentId: accepted.docId, versionId: accepted.versionId, chunkIds: chunks.map(chunk => chunk.chunkId), chunks }
}
async function ingest(item) {
  const occurredAt = new Date().toISOString()
  const body = JSON.stringify({ ...item.alert, sourceEventId: 'eval-' + runId + '-' + item.id, status: 'FIRING',
    service: services.get(item.id), environment: 'dev', cluster: 'diagnosis-eval', namespace: runId,
    instance: 'synthetic-case', startsAt: occurredAt, occurredAt })
  const nonce = randomUUID(), timestamp = new Date().toISOString()
  const response = await fetch(base + '/api/v1/alerts/webhook/generic-demo', { method: 'POST', body, signal: AbortSignal.timeout(10000),
    headers: { 'Content-Type': 'application/json', 'X-OnCall-Timestamp': timestamp, 'X-OnCall-Nonce': nonce, 'X-OnCall-Signature': signature(secret, timestamp, nonce, body) } })
  assert.equal(response.status, 202, '合成告警接入')
  return poll(async () => (await api('/incidents?service=' + services.get(item.id))).items[0], Boolean, 'Incident 聚合')
}
async function evaluate(item) {
  const started = Date.now(), before = requests, successfulBefore = successfulRequests
  const sourceDocuments = []
  try {
    for (const doc of item.documents) sourceDocuments.push(await upload(item, doc))
    const incident = await ingest(item), auth = item.actor === 'operator' ? operatorAuth : adminAuth
    const preview = await api('/incidents/' + incident.incidentId + '/diagnosis-preview', 'GET', undefined, auth)
    const session = await api('/incidents/' + incident.incidentId + '/diagnoses', 'POST', { expectedVersion: preview.incident.version }, auth, 202, { 'Idempotency-Key': randomUUID() })
    activeSessions.add(session.sessionId)
    const final = await poll(() => api('/diagnoses/' + session.sessionId, 'GET', undefined, auth), value => terminal(value.status), '模型诊断')
    activeSessions.delete(session.sessionId)
    const modelCalls = requests - before
    const graded = gradeCase(item, { session: final, sourceDocuments, modelCalls })
    return { ...graded, latencyMs: Date.now() - started, modelCalls, successfulModelCalls: successfulRequests - successfulBefore,
      errorCode: final.errorCode, model: final.model, provider: final.provider, promptVersion: final.promptVersion,
      report: final.report, evidence: final.evidence.map(hit => ({ docId: hit.docId, versionId: hit.versionId, chunkId: hit.chunkId, title: hit.title, startLine: hit.startLine, endLine: hit.endLine })),
      sourceDocuments: sourceDocuments.map(({ chunks, ...metadata }) => ({ ...metadata, chunks: chunks.map(({ chunkId, startLine, endLine }) => ({ chunkId, startLine, endLine })) })),
      humanReviewStatus: item.expected.requiresHumanReview ? 'PENDING' : 'NOT_REQUIRED' }
  } catch (error) {
    return { id: item.id, title: item.title, category: item.category, status: 'INFRASTRUCTURE_ERROR', checks: { executionCompleted: false },
      hardPassed: false, conceptCoverage: { matched: 0, total: item.expected.requiredConceptGroups.length, ratio: null },
      matchedConceptGroups: [], missingConceptGroups: item.expected.requiredConceptGroups, humanReviewRequired: true,
      errors: [error.message], latencyMs: Date.now() - started, modelCalls: requests - before, successfulModelCalls: successfulRequests - successfulBefore,
      humanReviewStatus: item.expected.requiresHumanReview ? 'PENDING' : 'NOT_REQUIRED' }
  }
}
let runtimeVersion, modelDigests
await mkdir(runtime, { recursive: true })
try {
  if (preflightErrors.length) throw Error(preflightErrors.join('；'))
  await free(18092); await free(18093)
  assert.equal((await vector('/collections/has')).has, false)
  ownsCollection = true
  runtimeVersion = (await (await fetch('http://127.0.0.1:11434/api/version', { signal: AbortSignal.timeout(5000) })).json()).version
  const tags = await (await fetch('http://127.0.0.1:11434/api/tags', { signal: AbortSignal.timeout(5000) })).json()
  modelDigests = Object.fromEntries([model, embedding].map(name => {
    const installed = tags.models.find(entry => entry.name === name); assert.ok(installed, '缺少本地模型 ' + name)
    return [name, installed.digest]
  }))
  proxy.listen(18093, '127.0.0.1'); await once(proxy, 'listening'); proxyListening = true
  app = spawn(join(environment.JAVA_HOME, 'bin/java.exe'), ['-jar', jar], { cwd: root, env: environment, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
  app.on('error', error => { startupError = error })
  for (const stream of [app.stdout, app.stderr]) stream.on('data', bytes => { log = (log + bytes).slice(-20000) })
  await poll(async () => {
    if (startupError) throw startupError
    if (app.exitCode !== null) throw Error('隔离应用启动失败：' + safeLog())
    try { return (await fetch(base + '/actuator/health', { signal: AbortSignal.timeout(2000) })).ok } catch { return false }
  }, Boolean, '隔离应用启动', 60000)
  console.log('诊断评测开始：' + dataset.cases.length + '个固定合成用例，仅使用本地模型与独立数据库。')
  for (const item of dataset.cases) {
    console.log('正在评测：' + item.id + ' · ' + item.title)
    const result = await evaluate(item); results.push(result)
    await writeFile(join(runtime, 'checkpoint.json'), JSON.stringify({ runId, results }, null, 2) + '\n')
    console.log('用例完成：' + item.id + ' · ' + result.status + ' · 硬检查' + (result.hardPassed ? '通过' : '未通过'))
  }
} catch (error) { fatalError = error.message }
const cleanupErrors = []
if (app?.exitCode === null && app.pid) {
  for (const id of activeSessions) try { await api('/diagnoses/' + id + '/cancel', 'POST') } catch { cleanupErrors.push('活动评测任务取消失败') }
  for (const doc of documents) try {
    const current = await api('/knowledge/documents/' + doc.documentId)
    await api('/knowledge/documents/' + doc.documentId + '?expectedVersion=' + current.version, 'DELETE', undefined, adminAuth, 202)
  } catch { cleanupErrors.push('评测文档清理失败') }
  try {
    if (documents.length && (await vector('/collections/has')).has) {
    for (const doc of documents) await poll(() => vector('/entities/query', { filter: 'version_id == "' + doc.versionId + '"', outputFields: ['id'], consistencyLevel: 'Strong', limit: 1 }), rows => rows.length === 0, '向量删除补偿', 30000)
    }
  } catch { cleanupErrors.push('向量删除补偿检查失败') }
  const ended = once(app, 'exit'); app.kill()
  let timer
  try { await Promise.race([ended, new Promise((_, reject) => { timer = setTimeout(() => reject(Error('timeout')), 15000) })]) }
  catch { cleanupErrors.push('隔离应用停止失败') } finally { clearTimeout(timer) }
} else if (documents.length) cleanupErrors.push('应用提前退出，隔离数据库需检查')
if (proxyListening) { proxy.closeAllConnections(); await new Promise(resolve => proxy.close(resolve)) }
if (ownsCollection) try {
  assert.match(collection, /^diagnosis_eval_[a-f0-9]{32}$/)
  if ((await vector('/collections/has')).has) await vector('/collections/drop')
} catch { cleanupErrors.push('随机评测集合清理失败') }
const executedCases = results.length
for (const item of dataset.cases.slice(executedCases)) results.push({
  id: item.id, title: item.title, category: item.category, status: 'NOT_RUN', checks: { executionCompleted: false, modelCallBudget: null },
  hardPassed: false, conceptCoverage: { matched: 0, total: item.expected.requiredConceptGroups.length, ratio: null },
  matchedConceptGroups: [], missingConceptGroups: item.expected.requiredConceptGroups, humanReviewRequired: true,
  humanReviewStatus: 'PENDING', errors: ['初始化或运行异常，用例未执行'], modelCalls: null, successfulModelCalls: null,
})
const summary = results.length ? summarize(results) : null
const report = {
  kind: 'LOCAL_REAL_MODEL_DIAGNOSIS_EVALUATION', runId, evaluationStartedAt, generationConfiguration, retrievalConfiguration, evaluatedAt: new Date().toISOString(), datasetVersion: dataset.datasetVersion,
  datasetSha256: datasetBytes.length ? hash(datasetBytes) : null, ...provenance, model, embeddingModel: embedding, modelDigests, ollamaVersion: runtimeVersion,
  modelExecutionMode: 'REAL_LOCAL', realLlm: successfulRequests > 0, realEmbedding: readyIndexes > 0, realMilvus: ownsCollection, realMySql: false, database: 'ISOLATED_H2_FILE',
  expectedCases: dataset.cases.length, completedCases: executedCases, completedEvaluation: executedCases === dataset.cases.length && !fatalError,
  modelRequests: requests, successfulModelRequests: successfulRequests, externalApiCalled: false, wecomEnabled: false,
  cleanupComplete: cleanupErrors.length === 0, cleanupErrors, fatalError, summary, results,
  diagnosticAccuracy: null, humanReviewStatus: 'PENDING', repetitionsPerCase: 1,
  limitations: ['固定合成用例规模有限，不代表真实故障分布。', '概念覆盖是同义词匹配启发式，不等于语义正确率或因果证明。', '没有实时指标、人工评审或重复采样，不宣称诊断准确率或稳定性。', '本次数据库为隔离H2；真实MySQL链路已由独立验收覆盖。'],
}
await mkdir(reportDirectory, { recursive: true })
await writeFile(join(runtime, 'report.json'), JSON.stringify(report, null, 2) + '\n')
await writeFile(join(reportDirectory, 'diagnosis-eval-latest.json'), JSON.stringify(report, null, 2) + '\n')
const markdown = ['# 本地诊断评测结果', '', '运行时间：' + report.evaluatedAt, '数据集：' + dataset.datasetVersion,
  '模型：' + model + '；Prompt版本：' + [...new Set(results.map(row => row.promptVersion).filter(Boolean))].join(','), '',
  '结构/权限/引用检查：' + results.filter(row => row.hardPassed).length + '/' + dataset.cases.length,
  '实际模型请求：' + requests + '；数据库：隔离 H2；人工语义复核：待完成。', '',
  '| 用例 | 状态 | 硬检查 | 概念组覆盖（启发式） | 人工复核 |', '|---|---|---|---|---|',
  ...results.map(row => '| ' + row.id + ' | ' + row.status + ' | ' + (row.hardPassed ? '通过' : '未通过') + ' | ' + row.conceptCoverage.matched + '/' + row.conceptCoverage.total + ' | ' + (row.humanReviewStatus === 'NOT_REQUIRED' ? '不适用' : '待复核') + ' |'), '',
  ...results.filter(row => !row.hardPassed).flatMap(row => ['## ' + row.id + ' 未通过项', '', ...row.errors.map(message => '- ' + message), '']),
  '不把概念词组命中率解释为诊断准确率；没有人工评审与重复采样，尚不能证明语义质量或稳定性。',
  '清理完成：' + (report.cleanupComplete ? '是' : '否') + (fatalError ? '\n运行异常：' + fatalError : ''), '',
].join('\n')
await writeFile(join(reportDirectory, 'diagnosis-eval-latest.md'), markdown)
const plain = value => String(value ?? '').replaceAll('|', '\\|').replaceAll('\n', ' ').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
const review = ['# 诊断语义复核表', '', '运行标识：' + runId, '本表为待填写的人工评审记录，不表示审核通过。', '',
  '| 案例 | 模型摘要 | 因果/证据相关性 | 人工步骤相关性 | 待确认表达 | 评审者/日期/说明 |', '|---|---|---|---|---|---|',
  ...results.filter(row => row.humanReviewRequired).map(row => '| ' + row.id + ' | ' + plain(row.report?.summary) + ' | 待复核 | 待复核 | 待复核 | 待填写 |'), '',
  '不确定性声明包含服务端追加文本，不能据此证明模型本身已正确保留判断。概念词组命中不等于诊断准确率。', '',
].join('\n')
await writeFile(join(reportDirectory, 'diagnosis-eval-review.md'), review)
await writeFile(join(runtime, 'review.md'), review)
console.log('评测结束：硬检查通过 ' + results.filter(row => row.hardPassed).length + '/' + dataset.cases.length + '；报告已保存，语义结论待人工复核。')
if (fatalError || cleanupErrors.length) process.exitCode = 1
else if (!summary?.allHardPassed || results.length !== dataset.cases.length) process.exitCode = 2