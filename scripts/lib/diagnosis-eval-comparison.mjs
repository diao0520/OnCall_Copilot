/** Pure comparison of observed evaluation reports. Text variation is not semantic accuracy. */
const object=value=>value!==null&&typeof value==='object'&&!Array.isArray(value)
const nonempty=value=>typeof value==='string'&&value.trim().length>0
const positive=value=>Number.isSafeInteger(value)&&value>0
const sha=value=>typeof value==='string'&&/^[a-f0-9]{64}$/i.test(value)
const ensure=(condition,message)=>{if(!condition)throw new Error('评测报告不合法：'+message)}
const canonical=(value,depth=0)=>{
  if(depth>32)throw new Error('评测报告嵌套过深')
  if(Array.isArray(value))return value.map(item=>canonical(item,depth+1))
  if(object(value))return Object.fromEntries(Object.keys(value).sort().map(key=>[key,canonical(value[key],depth+1)]))
  return value
}
const stable=value=>JSON.stringify(canonical(value))
const rows=report=>new Map(report.results.map(row=>[row.id,{...row,runAccepted:report.completedEvaluation===true&&report.cleanupComplete===true}]))
function validateReport(report){
  ensure(object(report)&&nonempty(report.runId),'缺少运行标识')
  ensure(positive(report.expectedCases)&&report.expectedCases<=1000,'预期案例数必须为正整数且不超过1000')
  ensure(Array.isArray(report.results)&&report.results.length<=report.expectedCases,'案例列表或数量错误')
  const seen=new Set()
  for(const row of report.results){
    ensure(object(row)&&nonempty(row.id)&&!seen.has(row.id),'案例ID缺失或重复');seen.add(row.id)
    ensure(typeof row.hardPassed==='boolean'&&nonempty(row.status),'案例状态或通过标记错误')
    ensure(object(row.checks)&&Object.values(row.checks).every(value=>value===null||typeof value==='boolean'),'硬检查值错误')
    const coverage=row.conceptCoverage
    ensure(object(coverage)&&Number.isSafeInteger(coverage.matched)&&Number.isSafeInteger(coverage.total)&&coverage.matched>=0&&coverage.total>=coverage.matched,'概念组计数错误')
    ensure(coverage.ratio===null||(Number.isFinite(coverage.ratio)&&coverage.total>0&&Math.abs(coverage.ratio-coverage.matched/coverage.total)<1e-10),'概念组比例错误')
    ensure(row.latencyMs==null||(Number.isFinite(row.latencyMs)&&row.latencyMs>=0),'耗时错误')
    ensure(row.modelCalls==null||(Number.isSafeInteger(row.modelCalls)&&row.modelCalls>=0),'模型调用数错误')
  }
  return report
}
function metadataIssues(report,label){
  const issues=[]
  for(const key of ['datasetVersion','model','embeddingModel','ollamaVersion'])if(!nonempty(report[key]))issues.push(label+'.'+key+' 缺失或无效')
  for(const key of ['datasetSha256','appJarSha256','graderSha256','runnerSha256'])if(!sha(report[key]))issues.push(label+'.'+key+' 缺失或无效')
  if(report.modelExecutionMode!=='REAL_LOCAL')issues.push(label+'.modelExecutionMode 不是明确的本地真实运行')
  if(!object(report.modelDigests)||!sha(report.modelDigests[report.model])||!sha(report.modelDigests[report.embeddingModel]))issues.push(label+'.modelDigests 缺失或无效')
  const generation=report.generationConfiguration
  if(!object(generation)||!Number.isFinite(generation.temperature)||generation.temperature<0||!positive(generation.maxOutputTokens)||!positive(generation.timeoutSeconds))issues.push(label+'.generationConfiguration 缺失或无效')
  const retrieval=report.retrievalConfiguration
  if(!object(retrieval)||!nonempty(retrieval.strategy)||typeof retrieval.allowFallback!=='boolean'||!positive(retrieval.limit))issues.push(label+'.retrievalConfiguration 缺失或无效')
  if(report.results.length!==report.expectedCases)issues.push(label+' 案例列表不完整')
  for(const row of report.results)if(!nonempty(row.promptVersion))issues.push(label+'.'+row.id+'.promptVersion 缺失或无效')
  return issues
}
function compatibility(a,b){
  const issues=[...metadataIssues(a,'baseline'),...metadataIssues(b,'candidate')]
  const keys=['datasetVersion','datasetSha256','appJarSha256','graderSha256','runnerSha256','model','embeddingModel','modelDigests','ollamaVersion','generationConfiguration','retrievalConfiguration']
  for(const key of keys)if(stable(a[key])!==stable(b[key]))issues.push(key+' 不一致')
  if(a.expectedCases!==b.expectedCases)issues.push('expectedCases 不一致')
  const ar=rows(a),br=rows(b)
  if(stable([...ar.keys()].sort())!==stable([...br.keys()].sort()))issues.push('案例ID集合不一致')
  for(const [id,row]of ar)if(br.has(id)&&row.promptVersion!==br.get(id).promptVersion)issues.push(id+'.promptVersion 不一致')
  return [...new Set(issues)]
}
function hardPass(row){return Boolean(row&&row.runAccepted===true&&['COMPLETED','PARTIAL'].includes(row.status)&&row.hardPassed===true&&Object.keys(row.checks).length>0&&Object.values(row.checks).every(value=>value===true))}
function idMap(row){
  const map=new Map()
  for(const doc of Array.isArray(row?.sourceDocuments)?row.sourceDocuments:[]){
    if(!object(doc)||!nonempty(doc.key))continue
    for(const [key,label]of [['documentId','document'],['versionId','version']])if(nonempty(doc[key]))map.set(doc[key],doc.key+'#'+label)
    if(Array.isArray(doc.chunkIds))doc.chunkIds.forEach((id,index)=>{if(nonempty(id))map.set(id,doc.key+'#chunk-'+index)})
  }
  return [...map.entries()].sort((a,b)=>b[0].length-a[0].length)
}
function normalize(value,mapping,depth=0){
  if(depth>32)throw new Error('评测报告嵌套过深')
  if(typeof value==='string')return mapping.reduce((text,[id,label])=>text.split(id).join(label),value)
  if(Array.isArray(value))return value.map(item=>normalize(item,mapping,depth+1))
  if(object(value))return Object.fromEntries(Object.entries(value).map(([key,item])=>[key,normalize(item,mapping,depth+1)]))
  return value
}
function reportVariant(row){return row?.report==null?null:stable(normalize(row.report,idMap(row)))}
function textVariant(row){
  const report=row?.report
  if(!object(report))return null
  const text={summary:report.summary,possibleCauses:Array.isArray(report.possibleCauses)?report.possibleCauses.map(cause=>({title:cause.title,reason:cause.reason,confidence:cause.confidence})):[],troubleshootingSteps:report.troubleshootingSteps,limitations:report.limitations}
  return stable(normalize(text,idMap(row)))
}
function ratio(row){return row?.conceptCoverage?.ratio??null}
function latency(row){return Number.isFinite(row?.latencyMs)?row.latencyMs:null}
function change(id,a,b,comparable){
  const before=ratio(a),after=ratio(b),beforeLatency=latency(a),afterLatency=latency(b)
  return {id,baselineStatus:a?.status??'MISSING',candidateStatus:b?.status??'MISSING',baselineHardPassed:hardPass(a),candidateHardPassed:hardPass(b),
    hardCheckRegression:comparable?hardPass(a)&&!hardPass(b):null,hardCheckImprovement:comparable?!hardPass(a)&&hardPass(b):null,
    conceptCoverageDelta:comparable&&before!==null&&after!==null?after-before:null,
    baselineLatencyMs:beforeLatency,candidateLatencyMs:afterLatency,latencyDeltaMs:comparable&&beforeLatency!==null&&afterLatency!==null?afterLatency-beforeLatency:null,
    reportTextChanged:textVariant(a)!==textVariant(b)}
}
export function compareEvaluations(baseline,candidate){
  validateReport(baseline);validateReport(candidate)
  const compatibilityIssues=compatibility(baseline,candidate),comparable=compatibilityIssues.length===0
  const a=rows(baseline),b=rows(candidate),ids=[...new Set([...a.keys(),...b.keys()])]
  const caseChanges=ids.map(id=>change(id,a.get(id),b.get(id),comparable))
  return {comparable,compatibilityIssues,baselineRunId:baseline.runId,candidateRunId:candidate.runId,
    regressions:comparable?caseChanges.filter(row=>row.hardCheckRegression).map(row=>row.id):null,
    improvements:comparable?caseChanges.filter(row=>row.hardCheckImprovement).map(row=>row.id):null,
    conceptCoverageRegressions:comparable?caseChanges.filter(row=>row.conceptCoverageDelta!==null&&row.conceptCoverageDelta<0).map(row=>row.id):null,
    caseChanges,latencyIsPerformanceGuarantee:false,
    observations:['文字差异仅记录文本版本变化，不推断语义正确性。','耗时为本次样本观测，不是性能保证。',...(comparable?[]:['配置或元数据不一致，未计算可比回归结论。'])]}
}
export function summarizeRepeatedEvaluations(reports,{expectedTrials=3}={}){
  ensure(Array.isArray(reports)&&reports.length>0,'重复评测报告不能为空')
  ensure(positive(expectedTrials)&&expectedTrials<=100,'预期轮数必须为1到100')
  ensure(reports.length<=expectedTrials,'报告数超过预期轮数，不能静默截断')
  reports.forEach(validateReport)
  ensure(new Set(reports.map(report=>report.runId)).size===reports.length,'重复runId不能冒充独立运行')
  const first=reports[0],compatibilityIssues=[...metadataIssues(first,'trial-1')]
  for(let index=1;index<reports.length;index++)compatibilityIssues.push(...compatibility(first,reports[index]).map(issue=>'trial-'+(index+1)+': '+issue))
  const comparable=compatibilityIssues.length===0
  const ids=[...new Set(reports.flatMap(report=>report.results.map(row=>row.id)))]
  const expectedCaseCount=Math.max(...reports.map(report=>report.expectedCases),ids.length)
  while(ids.length<expectedCaseCount)ids.push('__missing_case_'+ids.length)
  const maps=reports.map(rows)
  const cases=ids.map(id=>{
    const samples=Array.from({length:expectedTrials},(_,index)=>maps[index]?.get(id))
    const passedTrials=samples.filter(hardPass).length
    const variants=values=>new Set(values.filter(value=>value!==null)).size
    return {id,passedTrials,expectedTrials,allTrialsPassed:passedTrials===expectedTrials,anyTrialPassed:passedTrials>0,
      statuses:samples.map(row=>row?.status??'NOT_RUN'),reportVariants:variants(samples.map(reportVariant)),textVariants:variants(samples.map(textVariant)),
      conceptCoverageRatios:samples.map(ratio),latenciesMs:samples.map(latency)}
  })
  const passedTrialSlots=cases.reduce((sum,row)=>sum+row.passedTrials,0),caseCount=expectedCaseCount
  return {comparable,compatibilityIssues:[...new Set(compatibilityIssues)],expectedTrials,observedReports:reports.length,
    realRunsObserved:reports.filter(report=>report.modelExecutionMode==='REAL_LOCAL'&&report.realLlm===true).length,
    runIds:reports.map(report=>report.runId),caseCount,totalTrialSlots:caseCount*expectedTrials,passedTrialSlots,
    allTrialsPassCaseRate:comparable?cases.filter(row=>row.allTrialsPassed).length/caseCount:null,
    anyTrialPassCaseRate:comparable?cases.filter(row=>row.anyTrialPassed).length/caseCount:null,
    fixedDenominatorComplete:reports.length===expectedTrials&&reports.every(report=>report.results.length===report.expectedCases&&report.completedEvaluation===true&&report.cleanupComplete===true),
    cases,latencyIsPerformanceGuarantee:false,semanticCorrectnessEvaluated:false,
    observations:['所有轮次均通过与至少一次通过分开统计；未执行轮次仍占固定分母。','文本版本数不是语义质量或准确率，随机来源ID已归一化。','小规模合成样本不代表真实故障分布或未来成功概率。']}
}