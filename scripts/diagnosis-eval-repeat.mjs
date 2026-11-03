import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { spawn } from 'node:child_process'
import { createHash, randomUUID } from 'node:crypto'
import { fileURLToPath } from 'node:url'
import { resolve, join, relative, isAbsolute, sep } from 'node:path'
import { compareEvaluations, summarizeRepeatedEvaluations } from './lib/diagnosis-eval-comparison.mjs'
const root = fileURLToPath(new URL('..', import.meta.url))
const args = process.argv.slice(2)
let trials = 3, baselinePath = resolve(root, 'docs/evals/results/diagnosis-eval-latest.json')
for (let index = 0; index < args.length; index++) {
  const name = args[index], value = args[++index]
  if (name === '--trials' && /^(2|3|4|5)$/.test(value ?? '')) trials = Number(value)
  else if (name === '--baseline' && value && !value.startsWith('--')) baselinePath = resolve(root, value)
  else throw Error('参数不合法；使用 --trials 2到5，或 --baseline 项目内报告路径')
}
const inside = path => { const p = relative(root, path); return p !== '..' && !p.startsWith('..' + sep) && !isAbsolute(p) }
const output = resolve(root, process.env.ONCALL_EVAL_REPEAT_REPORT_DIR ?? 'docs/evals/results')
if (!inside(baselinePath) || !inside(output)) throw Error('基线与输出目录必须位于项目内')
const batchId = 'batch-' + randomUUID().replaceAll('-', '')
const directory = join(output, 'diagnosis-repeats', batchId), startedAt = new Date().toISOString()
const reports = [], attempts = [], executionErrors = []
const digest = bytes => createHash('sha256').update(bytes).digest('hex')
let baseline = null, baselineError = null, baselineSha256 = null
try { const bytes = await readFile(baselinePath); baselineSha256 = digest(bytes); baseline = JSON.parse(bytes.toString('utf8')) }
catch { baselineError = '基线不存在或JSON不可读取' }
await mkdir(directory, { recursive: true })
const provenance = { batchRunnerSha256: digest(await readFile(fileURLToPath(import.meta.url))), comparisonSha256: digest(await readFile(join(root, 'scripts/lib/diagnosis-eval-comparison.mjs'))) }
async function run(index, target) {
  console.log('开始第 ' + index + '/' + trials + ' 轮真实本地评测。')
  const child = spawn(process.execPath, [join(root, 'scripts/diagnosis-eval.mjs')], { cwd: root,
    env: { ...process.env, ONCALL_EVAL_REPORT_DIR: target }, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
  for (const stream of [child.stdout, child.stderr]) stream.on('data', bytes => process.stdout.write(bytes))
  return new Promise(resolve => { let spawnError = null; child.once('error', () => { spawnError = '评测子进程启动失败' }); child.once('close', exitCode => resolve({ exitCode, spawnError })) })
}
for (let trial = 1; trial <= trials; trial++) {
  const target = join(directory, 'trial-' + trial), execution = await run(trial, target)
  const artifact = join(target, 'diagnosis-eval-latest.json')
  let report = null, readError = null
  try { report = JSON.parse(await readFile(artifact, 'utf8')) } catch { readError = '本轮报告缺失或JSON不可读取' }
  if (execution.spawnError || readError) executionErrors.push('第' + trial + '轮：' + (execution.spawnError ?? readError))
  if (report) reports.push(report)
  attempts.push({ trial, ...execution, readError, report: relative(root, artifact).replaceAll('\\', '/'), runId: report?.runId ?? null })
  await writeFile(join(directory, 'checkpoint.json'), JSON.stringify({ batchId, expectedTrials: trials, attempts }, null, 2) + '\n')
}
let stability = null, aggregationError = null
try { stability = summarizeRepeatedEvaluations(reports, { expectedTrials: trials }) }
catch (error) { aggregationError = error.message; executionErrors.push('重复统计失败：' + error.message) }
const comparisons = reports.map(report => {
  if (!baseline) return { runId: report.runId, comparable: false, compatibilityIssues: [baselineError], regressions: null, improvements: null }
  try { return { runId: report.runId, ...compareEvaluations(baseline, report) } }
  catch (error) { return { runId: report.runId, comparable: false, compatibilityIssues: [error.message], regressions: null, improvements: null } }
})
const allEvaluationsCompleted = reports.length === trials && reports.every(report => report.completedEvaluation === true)
const cleanupComplete = reports.length === trials && reports.every(report => report.cleanupComplete === true)
const allAttemptsSuccessful = attempts.every(attempt => attempt.exitCode === 0 && !attempt.spawnError && !attempt.readError)
const batch = { kind: 'LOCAL_DIAGNOSIS_REPEATED_EVALUATION', batchId, startedAt, completedAt: new Date().toISOString(), ...provenance,
  expectedTrials: trials, attemptedTrials: attempts.length, observedReports: reports.length, allEvaluationsCompleted, cleanupComplete, allAttemptsSuccessful,
  executionErrors, aggregationError, baseline: { path: relative(root, baselinePath).replaceAll('\\', '/'), sha256: baselineSha256, error: baselineError },
  attempts, stability, comparisons, totalModelRequests: reports.reduce((sum, report) => sum + (report.modelRequests ?? 0), 0),
  externalApiCalled: reports.some(report => report.externalApiCalled === true), wecomEnabled: reports.some(report => report.wecomEnabled === true),
  semanticCorrectnessEvaluated: false, diagnosticAccuracy: null, humanReviewStatus: 'PENDING',
  limitations: ['仅覆盖固定8个合成案例；多轮通过不等于生产可靠性或真实故障准确率。', '归一化随机引用ID后记录文本变化，文字变化本身不代表语义错误。', '旧基线缺配置或版本不同则不可严格比较，不视为回归或改善。'] }
await mkdir(output, { recursive: true })
await writeFile(join(directory, 'batch.json'), JSON.stringify(batch, null, 2) + '\n')
await writeFile(join(output, 'diagnosis-repeat-latest.json'), JSON.stringify(batch, null, 2) + '\n')
const percent = value => value == null ? '不可计算' : (value * 100).toFixed(1) + '%'
const markdown = ['# 诊断重复评测与基线对比', '', '批次：' + batchId, '完成时间：' + batch.completedAt, '',
  '计划轮次：' + trials + '；实际报告：' + reports.length + '；实际LLM请求：' + batch.totalModelRequests + '。',
  '同版本可比：' + (stability?.comparable ? '是' : '否') + '；全部轮次完成：' + (allEvaluationsCompleted ? '是' : '否') + '。',
  '所有轮次均通过的案例比例：' + percent(stability?.allTrialsPassCaseRate), '至少一轮通过的案例比例：' + percent(stability?.anyTrialPassCaseRate), '',
  '| 案例 | 通过轮次/计划轮次 | 所有轮次通过 | 状态序列 | 文本版本数 |', '|---|---|---|---|---|',
  ...(stability?.cases ?? []).map(row => '| ' + row.id + ' | ' + row.passedTrials + '/' + trials + ' | ' + (row.allTrialsPassed ? '是' : '否') + ' | ' + row.statuses.join(' / ') + ' | ' + row.textVariants + ' |'), '',
  '## 每轮原始记录', '', ...attempts.map(attempt => '- [第' + attempt.trial + '轮](' + relative(output, resolve(root, attempt.report)).replaceAll('\\', '/') + ')，退出码 ' + attempt.exitCode), '',
  '## 与已有基线比较', '', ...comparisons.map((comparison, index) => comparison.comparable
    ? '- 第' + (index + 1) + '轮：可严格比较，硬检查退步 ' + comparison.regressions.length + ' 项，改善 ' + comparison.improvements.length + ' 项。'
    : '- 第' + (index + 1) + '轮：不可严格比较。' + comparison.compatibilityIssues.join('；')), '',
  '## 解释边界', '', ...batch.limitations.map(text => '- ' + text), '- 语义正确性仍待人工复核；本脚本没有模型自评分。',
  '- 临时资源清理完成：' + (cleanupComplete ? '是' : '否') + '。', '', ...executionErrors.map(text => '- 执行异常：' + text), ''].join('\n')
await writeFile(join(output, 'diagnosis-repeat-latest.md'), markdown)
console.log('重复评测已保存：' + reports.length + '/' + trials + '份报告；所有轮次通过比例 ' + percent(stability?.allTrialsPassCaseRate) + '。')
if (executionErrors.length || !allEvaluationsCompleted || !cleanupComplete || attempts.some(attempt => attempt.exitCode === 1)) process.exitCode = 1
else if (!allAttemptsSuccessful || !stability?.comparable || stability.allTrialsPassCaseRate !== 1) process.exitCode = 2