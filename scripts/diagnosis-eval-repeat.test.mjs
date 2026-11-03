import test from 'node:test'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { readFile } from 'node:fs/promises'
import { randomUUID } from 'node:crypto'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
const root=fileURLToPath(new URL('..',import.meta.url))
async function execute(args,env){
 const child=spawn(process.execPath,[join(root,'scripts/diagnosis-eval-repeat.mjs'),...args],{cwd:root,windowsHide:true,env:{...process.env,...env},stdio:['ignore','pipe','pipe']})
 let log='';child.stdout.on('data',part=>{log+=part});child.stderr.on('data',part=>{log+=part})
 const code=await new Promise((resolve,reject)=>{child.once('error',reject);child.once('close',resolve)})
 return {code,log}
}
test('三轮缺包失败全部保留，不能冒充稳定通过或触发模型',async()=>{
 const output=join(root,'.local/diagnosis-eval','repeat-test-'+randomUUID())
 const baselinePath=join(root,'docs/evals/results/diagnosis-eval-latest.json')
 const before=await readFile(baselinePath)
 const {code,log}=await execute(['--trials','3'],{ONCALL_EVAL_APP_JAR:join(output,'missing.jar'),ONCALL_EVAL_REPEAT_REPORT_DIR:output})
 assert.equal(code,1,log)
 const batch=JSON.parse(await readFile(join(output,'diagnosis-repeat-latest.json'),'utf8'))
 assert.equal(batch.expectedTrials,3);assert.equal(batch.observedReports,3)
 assert.equal(batch.totalModelRequests,0);assert.equal(batch.allEvaluationsCompleted,false)
 assert.equal(batch.stability.totalTrialSlots,24);assert.equal(batch.stability.passedTrialSlots,0)
 assert.equal(batch.stability.comparable,false);assert.equal(batch.stability.allTrialsPassCaseRate,null)
 assert.ok(batch.attempts.every(attempt=>attempt.exitCode===1))
 assert.ok(batch.comparisons.every(comparison=>comparison.comparable===false&&comparison.regressions===null))
 assert.deepEqual(await readFile(baselinePath),before)
})
test('拒绝无界或非法重复轮数',async()=>{
 for(const value of ['0','1','6','3.5','NaN']){
  const result=await execute(['--trials',value],{})
  assert.notEqual(result.code,0);assert.ok(result.log.includes('参数不合法'))
 }
})