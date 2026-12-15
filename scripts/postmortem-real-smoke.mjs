import assert from 'node:assert/strict'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {readFile,writeFile,mkdir,rm} from 'node:fs/promises'
import {randomUUID,randomBytes,createHash} from 'node:crypto'
import {createServer as tcpServer} from 'node:net'
import {createServer as httpServer} from 'node:http'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {signature} from './demo-alert.mjs'
const root=fileURLToPath(new URL('..',import.meta.url)),runId=randomUUID().replaceAll('-',''),runtime=join(root,'.local/postmortem-real',runId)
const base='http://127.0.0.1:18100',monitorBase='http://127.0.0.1:19100',collection='postmortem_real_'+runId
const jar=process.env.ONCALL_ACCEPTANCE_JAR??join(root,'alert-service/.build-postmortem/alert-service-0.1.0-SNAPSHOT-exec.jar')
const passwords={admin:randomBytes(24).toString('hex'),operator:randomBytes(24).toString('hex')},secret=randomBytes(32).toString('hex')
const authentication=user=>'Basic '+Buffer.from(user+':'+passwords[user]).toString('base64')
const env={...Object.fromEntries(Object.entries(process.env).filter(([key])=>!/^(ONCALL_|SPRING_|SERVER_PORT)/.test(key))),SERVER_PORT:'18100',SPRING_PROFILES_ACTIVE:'local',
 SPRING_DATASOURCE_URL:'jdbc:h2:file:'+join(runtime,'db').replaceAll('\\','/')+';MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE',SPRING_DATASOURCE_USERNAME:'sa',SPRING_DATASOURCE_PASSWORD:'',
 ONCALL_ADMIN_PASSWORD:passwords.admin,ONCALL_OPERATOR_PASSWORD:passwords.operator,ONCALL_WEBHOOK_SECRET:secret,
 ONCALL_SCOPE_SERVICES:'order-service',ONCALL_SCOPE_ENVIRONMENTS:'dev',ONCALL_MESSAGING_MODE:'local',ONCALL_WORKER_ENABLED:'true',
 ONCALL_NOTIFICATION_ENABLED:'false',ONCALL_KNOWLEDGE_WORKER_ENABLED:'true',ONCALL_VECTOR_ENABLED:'true',ONCALL_VECTOR_WORKER_ENABLED:'true',
 ONCALL_EMBEDDING_PROVIDER:'LOCAL',ONCALL_LOCAL_EMBEDDING_ENDPOINT:'http://127.0.0.1:11434/v1/embeddings',
 ONCALL_LOCAL_EMBEDDING_MODEL:'qwen3-embedding:0.6b',ONCALL_LOCAL_EMBEDDING_DIMENSION:'1024',
 ONCALL_LOCAL_EMBEDDING_REVISION:'ollama-qwen3-embedding-0.6b-v1',ONCALL_LOCAL_EMBEDDING_COLLECTION:collection,
 ONCALL_MILVUS_ENDPOINT:'http://127.0.0.1:19530',ONCALL_MILVUS_TOKEN:'',
 ONCALL_LLM_ENABLED:'false',ONCALL_DIAGNOSIS_WORKER_ENABLED:'false',ONCALL_RECOVERY_WORKER_ENABLED:'true',
 ONCALL_POSTMORTEM_WORKER_ENABLED:'true',ONCALL_TOOLS_ENABLED:'true',ONCALL_TOOLS_ALLOWED_HOSTS:'127.0.0.1'}
const signalStartedAt=new Date().toISOString()
let child,logs='',report,monitor,ownsCollection=false
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms))
async function free(port){const p=tcpServer();p.listen(port,'127.0.0.1');await once(p,'listening');await new Promise(resolve=>p.close(resolve))}
async function poll(action,test,label,timeout=150000){const end=Date.now()+timeout;while(Date.now()<end){const v=await action();if(test(v))return v;if(child&&child.exitCode!==null)throw Error('隔离应用退出');await delay(400)}throw Error('超时：'+label)}
async function api(path,method='GET',body,user='operator',status=200,key){
 const r=await fetch(base+'/api/v1'+path,{method,redirect:'error',signal:AbortSignal.timeout(20000),headers:{Authorization:authentication(user),'Content-Type':'application/json','X-OnCall-Client':'web',...(key?{'Idempotency-Key':key}:{})},body:body===undefined?undefined:JSON.stringify(body)})
 const parsed=await r.json();assert.equal(r.status,status,method+' '+path+' '+parsed.code);return parsed.data
}
async function vector(route,body={}){const r=await fetch('http://127.0.0.1:19530/v2/vectordb'+route,{method:'POST',redirect:'error',signal:AbortSignal.timeout(15000),headers:{'Content-Type':'application/json'},body:JSON.stringify({collectionName:collection,...body})});assert.equal(r.status,200);const v=await r.json();assert.equal(v.code,0);return v.data}
async function alert(status){const now=new Date().toISOString(),nonce=randomUUID(),body=JSON.stringify({sourceEventId:runId,status,severity:'SEV2',title:'Postmortem回灌 '+runId,alertName:'POSTMORTEM_REVIEW',service:'order-service',environment:'dev',cluster:'isolated',namespace:runId,instance:'demo',startsAt:signalStartedAt,occurredAt:now});const r=await fetch(base+'/api/v1/alerts/webhook/generic-demo',{method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),body,headers:{'Content-Type':'application/json','X-OnCall-Timestamp':now,'X-OnCall-Nonce':nonce,'X-OnCall-Signature':signature(secret,now,nonce,body)}});assert.equal(r.status,202)}
await mkdir(runtime,{recursive:true});await rm(join(root,'docs/verification/postmortem-real-smoke.json'),{force:true})
await free(18100);await free(19100)
try{
 assert.equal((await vector('/collections/has')).has,false);ownsCollection=true
 monitor=httpServer((req,res)=>{const u=new URL(req.url,monitorBase);if(u.pathname!=='/api/v1/query_range'){res.writeHead(404).end();return}const start=Number(u.searchParams.get('start')),end=Number(u.searchParams.get('end'));res.setHeader('Content-Type','application/json');res.end(JSON.stringify({status:'success',data:{resultType:'matrix',result:[{metric:{},values:[[start+1,'0.2'],[end,'0.2']]}]}}))})
 monitor.listen(19100,'127.0.0.1');await once(monitor,'listening')
 const hash=createHash('sha256').update(await readFile(jar)).digest('hex')
 child=spawn((process.env.JAVA_HOME ? process.env.JAVA_HOME + '/bin/java.exe' : 'java'),['-jar',jar],{cwd:root,env,windowsHide:true,stdio:['ignore','pipe','pipe']})
 for(const stream of [child.stdout,child.stderr])stream.on('data',b=>{logs=(logs+b).slice(-30000)})
 await poll(async()=>{try{return(await fetch(base+'/actuator/health',{signal:AbortSignal.timeout(2000)})).ok}catch{return false}},Boolean,'启动',60000)
 await api('/tool-targets','POST',{service:'order-service',environment:'dev',displayName:'显式模拟Prometheus',enabled:true,provider:'HTTP',metricsUrl:monitorBase,externalServiceName:'order-service'},'admin')
 const rule=await api('/recovery-rules','POST',{name:'模拟监控用于闭环前置',service:'order-service',environment:'dev',selector:'PROCESS_CPU_LOAD',unit:'ratio',comparator:'LTE',threshold:.8,windowSeconds:30,sampleIntervalSeconds:30,minCoverage:1,maxSampleAgeSeconds:60,validSeconds:600,enabled:true},'admin')
 await alert('FIRING')
 let incident=await poll(async()=>(await api('/incidents?service=order-service')).items[0],Boolean,'聚合')
 const approval=await api('/approvals','POST',{incidentId:incident.incidentId,expectedIncidentVersion:incident.version,title:'真实HTTP链路的人工记录',solutionProposal:'模拟监控只用于验收，不声明生产恢复',assigneeId:'operator',purpose:'PRIMARY',riskLevel:'LOW'},'operator',200,randomUUID())
 const approved=await api('/approvals/'+approval.approvalId+'/decisions','POST',{action:'APPROVE',expectedVersion:approval.version,reason:'批准隔离验收'},'admin',200,randomUUID())
 let order=await api('/work-orders','POST',{approvalId:approved.approvalId,approvedVersion:approved.approvedVersion},'operator',200,randomUUID())
 const act=async body=>{order=await api('/work-orders/'+order.workOrderId+'/actions','POST',{expectedVersion:order.version,...body},body.action==='ASSIGN'?'admin':'operator',200,randomUUID())}
 await act({action:'ASSIGN',assigneeId:'operator',reason:'分配隔离验收'})
 await act({action:'START',reason:'开始人工处置记录'})
 await act({action:'SUBMIT_FOR_VERIFICATION',reason:'等待模拟恢复观测',actualActions:'人工记录测试环境，未执行生产修复',actionResult:'受控HTTP模拟指标',evidence:'显式mock监控',performedAt:new Date().toISOString()})
 await alert('RESOLVED');console.log('等待30秒恢复前置窗口；监控为显式模拟，Embedding与Milvus是真实本机服务。');await delay(31000)
 const check=await api('/work-orders/'+order.workOrderId+'/recovery-checks','POST',{ruleId:rule.ruleId,expectedWorkOrderVersion:order.version},'operator',200,randomUUID())
 const passed=await poll(()=>api('/recovery-checks/'+check.checkId),x=>['COMPLETED','FAILED'].includes(x.status),'模拟恢复判定');assert.equal(passed.result,'PASS',passed.errorCode)
 const closure={checkId:check.checkId,reason:'隔离验收完成',customerImpact:'无真实客户，仅演示',resolvedAt:passed.windowEnd}
 order=await api('/work-orders/'+order.workOrderId+'/recovery-actions','POST',{...closure,action:'RESOLVE',expectedVersion:order.version},'operator',200,randomUUID())
 order=await api('/work-orders/'+order.workOrderId+'/recovery-actions','POST',{...closure,action:'CLOSE',expectedVersion:order.version},'operator',200,randomUUID())
 incident=await api('/incidents/'+incident.incidentId)
 for(const action of ['START_INVESTIGATION','MARK_MITIGATED'])incident=await api('/incidents/'+incident.incidentId+'/transitions','POST',{action,expectedVersion:incident.version,reason:'隔离人工处理'},'operator')
 for(const action of ['RESOLVE','CLOSE'])incident=await api('/incidents/'+incident.incidentId+'/recovery-actions','POST',{...closure,action,expectedVersion:incident.version},'operator',200,randomUUID())
 let pm=await api('/incidents/'+incident.incidentId+'/postmortems','POST',{expectedIncidentVersion:incident.version},'operator',200,randomUUID())
 assert.equal(pm.content.rootCauseConfirmed,false)
 const keyword='postmortemtoken'+runId
 pm=await api('/postmortems/'+pm.postmortemId,'PUT',{expectedVersion:pm.version,...pm.content,title:'复盘回灌 '+keyword,summary:'真实知识向量回灌 '+keyword,rootCause:'模拟恢复用于链路验收，根因尚未确认',rootCauseConfirmed:false,limitations:'监控是显式mock；不是业务生产恢复证据',actionItems:'operator 人工补充真实指标；截止日期待确认；OPEN'},'operator',200,randomUUID())
 const search=strategy=>api('/knowledge/search','POST',{query:keyword,service:'order-service',environment:'dev',limit:20,strategy,allowFallback:true})
 assert.equal((await search('KEYWORD')).items.length,0)
 const action=async(kind,user)=>{pm=await api('/postmortems/'+pm.postmortemId+'/actions','POST',{action:kind,expectedVersion:pm.version,reason:'隔离人工审核 '+kind},user,200,randomUUID())}
 await action('SUBMIT','operator')
 await api('/postmortems/'+pm.postmortemId+'/actions','POST',{action:'APPROVE',expectedVersion:pm.version,reason:'不得自审'},'operator',403,randomUUID())
 await action('APPROVE','admin');await action('PUBLISH','admin')
 const publishedVersion=pm.version,publishKey=randomUUID()
 await api('/postmortems/'+pm.postmortemId+'/actions','POST',{action:'PUBLISH',expectedVersion:publishedVersion-1,reason:'重复点击不同请求'},'admin',409,publishKey)
 pm=await poll(()=>api('/postmortems/'+pm.postmortemId),x=>['READY','FAILED','WAITING_CONFIGURATION'].includes(x.indexStatus),'真实Embedding/Milvus索引');assert.equal(pm.indexStatus,'READY',pm.errorCode)
 assert.ok(pm.kbDocumentId&&pm.kbVersionId&&pm.indexId)
 const keywordResult=await search('KEYWORD'),denseResult=await search('DENSE')
 assert.ok(keywordResult.items.some(x=>x.versionId===pm.kbVersionId));assert.ok(denseResult.items.some(x=>x.versionId===pm.kbVersionId))
 const sourceId=pm.postmortemId,versionId=pm.kbVersionId,documentId=pm.kbDocumentId
 const doc=await api('/knowledge/documents/'+documentId,'GET',undefined,'admin')
 await api('/knowledge/documents/'+documentId+'/publish','POST',{versionId,expectedVersion:doc.version},'admin',409)
 await action('WITHDRAW','admin')
 for(const strategy of ['KEYWORD','DENSE','HYBRID'])assert.equal((await search(strategy)).items.length,0)
 report={runId,validatedAt:new Date().toISOString(),jarSha256:hash,sourceIncidentStatus:incident.status,postmortemId:sourceId,kbDocumentId:documentId,kbVersionId:versionId,
 realEmbedding:true,realMilvus:true,embeddingDimension:1024,mockMonitoring:true,realBusinessRecovery:false,unconfirmedRootCauseRetained:true,
 unpublishedNotSearchable:true,independentReview:true,keywordAndDenseAfterReady:true,genericPublishBlocked:true,withdrawalBlocksAllStrategies:true,notificationEnabled:false,formalDatabaseTouched:false}
}finally{
 if(child&&child.exitCode===null){const ended=once(child,'exit');child.kill();let timer;try{await Promise.race([ended,new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('隔离应用退出超时')),15000)})])}finally{clearTimeout(timer)}assert.ok(child.exitCode!==null||child.signalCode!==null)}
 if(monitor)await new Promise(resolve=>monitor.close(resolve))
 if(ownsCollection){assert.match(collection,/^postmortem_real_[a-f0-9]{32}$/);if((await vector('/collections/has')).has)await vector('/collections/drop')}
 for(const value of [...Object.values(passwords),secret])logs=logs.replaceAll(value,'[REDACTED]')
 await writeFile(join(runtime,'service.log'),logs,'utf8')
}
await mkdir(join(root,'docs/verification'),{recursive:true});await writeFile(join(root,'docs/verification/postmortem-real-smoke.json'),JSON.stringify({...report,cleanupComplete:true},null,2)+'\n','utf8')
console.log('复盘独立审核、真实Embedding/Milvus回灌、READY召回与撤回隔离验收通过。')
