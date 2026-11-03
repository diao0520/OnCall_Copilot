import test from 'node:test'
import assert from 'node:assert/strict'
import {readFile} from 'node:fs/promises'
import {spawn} from 'node:child_process'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
const root=fileURLToPath(new URL('..',import.meta.url))
const baseline='docs/evals/results/diagnosis-eval-latest.json'
async function execute(args){
 const child=spawn(process.execPath,[join(root,'scripts/diagnosis-eval-compare.mjs'),...args],{cwd:root,windowsHide:true,stdio:['ignore','pipe','pipe']})
 let log='';child.stdout.on('data',part=>{log+=part});child.stderr.on('data',part=>{log+=part})
 const code=await new Promise((resolve,reject)=>{child.once('error',reject);child.once('close',resolve)})
 return {code,log}
}
test('比较CLI拒绝覆盖原始报告和Windows大小写别名',async()=>{
 const before=await readFile(join(root,baseline))
 const variants=[baseline,...(process.platform==='win32'?[baseline.toUpperCase()]:[])]
 for(const output of variants){const result=await execute([baseline,baseline,'--output',output]);assert.notEqual(result.code,0);assert.ok(result.log.includes('不能覆盖原始报告'))}
 assert.deepEqual(await readFile(join(root,baseline)),before)
})
test('比较CLI拒绝参数缺失和项目外路径',async()=>{
 let result=await execute([]);assert.notEqual(result.code,0);assert.ok(result.log.includes('用法'))
 result=await execute([baseline,baseline,'--output','../outside-report.json']);assert.notEqual(result.code,0);assert.ok(result.log.includes('必须位于项目内'))
})