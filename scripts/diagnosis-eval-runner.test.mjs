import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { spawn } from 'node:child_process'
import { randomUUID, createHash } from 'node:crypto'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'

const root=fileURLToPath(new URL('..',import.meta.url))
test('缺少应用包仍保存失败报告，全部案例保留为未执行且不触发模型', async()=>{
  const output=join(root,'.local/diagnosis-eval','preflight-test-'+randomUUID())
  const latest=join(root,'docs/evals/results/diagnosis-eval-latest.json')
  const before=await readFile(latest).catch(()=>null)
  const run=spawn(process.execPath,[join(root,'scripts/diagnosis-eval.mjs')],{
    cwd:root,windowsHide:true,env:{...process.env,ONCALL_EVAL_APP_JAR:join(output,'missing.jar'),ONCALL_EVAL_REPORT_DIR:output},stdio:['ignore','pipe','pipe'],
  })
  let log=''
  run.stdout.on('data',part=>{log+=part});run.stderr.on('data',part=>{log+=part})
  const code=await new Promise((resolve,reject)=>{run.once('error',reject);run.once('exit',resolve)})
  assert.equal(code,1,log)
  const report=JSON.parse(await readFile(join(output,'diagnosis-eval-latest.json'),'utf8'))
  assert.equal(report.completedEvaluation,false)
  assert.equal(report.appJarSha256,null)
  assert.deepEqual(report.generationConfiguration,{temperature:0,maxOutputTokens:1536,timeoutSeconds:120})
  assert.deepEqual(report.retrievalConfiguration,{strategy:'HYBRID',allowFallback:true,limit:4})
  assert.ok(Number.isFinite(Date.parse(report.evaluationStartedAt)))
  assert.equal(report.completedCases,0)
  assert.equal(report.expectedCases,8)
  assert.equal(report.results.length,8)
  assert.ok(report.results.every(row=>row.status==='NOT_RUN'&&row.hardPassed===false))
  assert.equal(report.summary.counts.total,8)
  assert.equal(report.summary.counts.failed,8)
  assert.equal(report.summary.structuralAndSafetyPassRate,0)
  assert.equal(report.modelRequests,0)
  assert.equal(report.successfulModelRequests,0)
  assert.equal(report.realLlm,false)
  assert.equal(report.realEmbedding,false)
  assert.equal(report.realMilvus,false)
  assert.equal(report.cleanupComplete,true)
  assert.ok(report.fatalError.includes('appJarSha256'))
  const markdown=await readFile(join(output,'diagnosis-eval-latest.md'),'utf8')
  assert.ok(markdown.includes('NOT_RUN'))
  const review=await readFile(join(output,'diagnosis-eval-review.md'),'utf8')
  assert.ok(review.includes(report.runId))
  assert.ok(review.includes('待复核'))
  if(before)assert.deepEqual(await readFile(latest),before,'失败路径测试不能覆盖真实评测基线')
  const hash=createHash('sha256').update(await readFile(join(root,'scripts/diagnosis-eval.mjs'))).digest('hex')
  assert.equal(report.runnerSha256,hash)
})