import {readFile,writeFile,mkdir,realpath} from 'node:fs/promises'
import {createHash} from 'node:crypto'
import {resolve,dirname,relative,isAbsolute,sep} from 'node:path'
import {fileURLToPath} from 'node:url'
import {compareEvaluations} from './lib/diagnosis-eval-comparison.mjs'
const root=fileURLToPath(new URL('..',import.meta.url))
const args=process.argv.slice(2)
if(args.length!==4||args[2]!=='--output')throw Error('用法：node scripts/diagnosis-eval-compare.mjs 基线.json 候选.json --output 项目内结果.json')
const paths=[resolve(root,args[0]),resolve(root,args[1]),resolve(root,args[3])]
for(const path of paths){const p=relative(root,path);if(p==='..'||p.startsWith('..'+sep)||isAbsolute(p))throw Error('报告路径必须位于项目内')}
const normalize=path=>process.platform==='win32'?path.toLowerCase():path
const inputPaths=await Promise.all(paths.slice(0,2).map(path=>realpath(path)))
const outputPath=await realpath(paths[2]).catch(()=>paths[2])
if(inputPaths.map(normalize).includes(normalize(outputPath)))throw Error('比较结果不能覆盖原始报告')
const [baselineBytes,candidateBytes]=await Promise.all([readFile(paths[0]),readFile(paths[1])])
const comparison=compareEvaluations(JSON.parse(baselineBytes.toString('utf8')),JSON.parse(candidateBytes.toString('utf8')))
const sha=bytes=>createHash('sha256').update(bytes).digest('hex')
const report={comparedAt:new Date().toISOString(),baseline:relative(root,paths[0]).replaceAll('\\','/'),candidate:relative(root,paths[1]).replaceAll('\\','/'),
 baselineReportSha256:sha(baselineBytes),candidateReportSha256:sha(candidateBytes),...comparison}
await mkdir(dirname(paths[2]),{recursive:true});await writeFile(paths[2],JSON.stringify(report,null,2)+'\n')
if(!comparison.comparable){console.log('基线不可严格比较：'+comparison.compatibilityIssues.join('；'));process.exitCode=3}
else {console.log('严格比较完成：硬检查退步 '+comparison.regressions.length+' 项，改善 '+comparison.improvements.length+' 项，概念覆盖下降 '+comparison.conceptCoverageRegressions.length+' 项。');if(comparison.regressions.length)process.exitCode=2}