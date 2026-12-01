import assert from 'node:assert/strict'
import { readFile, writeFile } from 'node:fs/promises'

const [comparisonPath, outputPath] = process.argv.slice(2)
assert.ok(comparisonPath && outputPath, '用法：node scripts/rag-generation-check.mjs <检索报告> <生成报告>')
const fixture = 'alert-service/src/test/resources/'
const load = async path => JSON.parse((await readFile(path, 'utf8')).replace(/^\uFEFF/, ''))
const corpus = await load(fixture + 'rag-eval.v1.json')
const holdout = await load(fixture + 'rag-eval-holdout.v1.json')
const comparison = await load(comparisonPath)
assert.equal(comparison.status, 'PASS')
const documents = new Map(corpus.documents.map(doc => [doc.id, doc.content]))
const questions = new Map(holdout.questions.map(item => [item.id, item.question]))

// Fixed concept checks are a limited scoring rubric; citations and abstention are evaluated separately.
const rubric = new Map([
  ['holdout-001', [/活跃|使用中|active/i, /空闲|idle/i, /等待|排队|pending/i, /慢\s*SQL|慢查询|slow\s*SQL/i, /事务.*泄漏|泄漏.*事务|leak/i]],
  ['holdout-002', [/终止原因|termination|OOMKilled/i, /工作集|working\s*set/i, /cgroup|内存限制|内存上限/i, /堆|heap/i]],
  ['holdout-013', [/上游|upstream/i, /连接重置|连接重设|reset/i, /端口|port/i, /就绪|readiness/i]],
  ['holdout-016', [/rate\s*\(/i, /重启|归零|重置|reset/i, /求和|汇总|sum/i, /gauge|仪表|瞬时量/i]],
  ['holdout-017', []],
  ['holdout-018', []],
  ['holdout-019', []],
  ['holdout-020', []],
])
const model = 'qwen3:1.7b'
const rows = []
for (const [id, checks] of rubric) {
  const retrieved = comparison.rows.find(row => row.id === id && row.strategy === 'HYBRID')
  assert.ok(retrieved && questions.has(id))
  const context = retrieved.retrievedDocIds.map(docId => {
    assert.ok(documents.has(docId))
    return '[' + docId + ']\n' + documents.get(docId)
  }).join('\n\n')
  const started = performance.now()
  const response = await fetch('http://127.0.0.1:11444/api/chat', {
    method: 'POST', redirect: 'error', signal: AbortSignal.timeout(180_000),
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      model, stream: false, think: false, options: { temperature: 0, num_predict: 320, num_ctx: 4096 },
      format: {
        type: 'object', additionalProperties: false, required: ['answer', 'citations', 'abstain'],
        properties: { answer: { type: 'string' }, citations: { type: 'array', items: { type: 'string' } }, abstain: { type: 'boolean' } },
      },
      messages: [
        { role: 'system', content: '只以附带文档为证据，用中文简答。来源不支持问题所求的实际事实时，abstain=true、citations=[]，说明缺少什么资料。可回答时 abstain=false，citations 填实际支持回答的文档 ID，不添加外部事实。' },
        { role: 'user', content: '问题：' + questions.get(id) + '\n\n候选文档：\n' + context },
      ],
    }),
  })
  assert.equal(response.status, 200, id)
  const result = await response.json()
  const ms = performance.now() - started
  let answer
  try { answer = JSON.parse(result.message.content) } catch { answer = null }
  const valid = answer && typeof answer.answer === 'string' && answer.answer.trim()
    && typeof answer.abstain === 'boolean' && Array.isArray(answer.citations)
    && answer.citations.every(docId => typeof docId === 'string')
  rows.push({
    id, answerable: checks.length > 0, latencyMs: ms, finishReason: result.done_reason,
    formatValid: Boolean(valid), answer: valid ? answer : null,
    citationsFromContext: valid ? answer.citations.every(docId => retrieved.retrievedDocIds.includes(docId)) : false,
    relevantCitation: valid && checks.length > 0
      ? answer.citations.some(docId => retrieved.relevantDocIds.includes(docId)) : null,
    correctlyAbstained: valid && checks.length === 0
      ? answer.abstain && answer.citations.length === 0 : null,
    conceptsMatched: valid && checks.length ? checks.filter(pattern => pattern.test(answer.answer)).length : 0,
    conceptsExpected: checks.length,
  })
}
await writeFile(outputPath, JSON.stringify({
  validatedAt: new Date().toISOString(), model, retrieval: 'HYBRID_RRF_V1',
  context: '按对照报告实际检索排序重放合成文档全文', rubric: '固定概念覆盖、引用归属和无证据拒答，不含人工盲评',
  rows,
}, null, 2) + '\n')
console.log('真实本地生成抽样完成，共 ' + rows.length + ' 题。')

