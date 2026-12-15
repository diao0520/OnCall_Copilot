import assert from 'node:assert/strict'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {readFile,writeFile,mkdir,rm} from 'node:fs/promises'
import {randomUUID,randomBytes,createHash} from 'node:crypto'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {createServer} from 'node:net'
import {signature} from './demo-alert.mjs'

const root=fileURLToPath(new URL('..',import.meta.url)),runId=randomUUID().replaceAll('-','')
const runtime=join(root,'.local/adaptive-real',runId)
const base='http://127.0.0.1:18097',jar=process.env.ONCALL_ACCEPTANCE_JAR??join(root,'alert-service/.build-adaptive/alert-service-0.1.0-SNAPSHOT-exec.jar')
const password=randomBytes(24).toString('hex'),secret=randomBytes(32).toString('hex')
const auth='Basic '+Buffer.from('admin:'+password).toString('base64')
const service='oncall-alert-service',title='JVM heap health '+runId
const inherited=Object.fromEntries(Object.entries(process.env).filter(([key])=>!/^(ONCALL_|SPRING_|SERVER_PORT)/.test(key)))
const env={...inherited,SERVER_PORT:'18097',SPRING_PROFILES_ACTIVE:'local',
 SPRING_DATASOURCE_URL:'jdbc:h2:file:'+join(runtime,'db').replaceAll('\\','/')+';MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE',
 SPRING_DATASOURCE_USERNAME:'sa',SPRING_DATASOURCE_PASSWORD:'',
 ONCALL_ADMIN_PASSWORD:password,ONCALL_OPERATOR_PASSWORD:randomBytes(24).toString('hex'),ONCALL_WEBHOOK_SECRET:secret,
 ONCALL_MESSAGING_MODE:'local',ONCALL_WORKER_ENABLED:'true',ONCALL_NOTIFICATION_ENABLED:'false',
 ONCALL_KNOWLEDGE_WORKER_ENABLED:'true',ONCALL_VECTOR_ENABLED:'false',ONCALL_VECTOR_WORKER_ENABLED:'false',
 ONCALL_DIAGNOSIS_WORKER_ENABLED:'true',ONCALL_TOOLS_ENABLED:'true',ONCALL_TOOLS_SELF_ENVIRONMENT:'dev',
 ONCALL_DIAGNOSIS_GRAPH_ADAPTIVE_ENABLED:'true',ONCALL_LLM_ENABLED:'true',ONCALL_LLM_PROVIDER:'LOCAL',
 ONCALL_LOCAL_LLM_MODEL:'qwen3:1.7b',ONCALL_LOCAL_LLM_ENDPOINT:'http://127.0.0.1:11434/v1/chat/completions',
 ONCALL_LLM_TIMEOUT_SECONDS:'120',ONCALL_LLM_MAX_OUTPUT_TOKENS:'1536'}
let child,log='',report
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms))
async function poll(action,test,label,timeout=190000){const until=Date.now()+timeout;while(Date.now()<until){if(child&&child.exitCode!==null)throw Error('隔离服务退出');const value=await action();if(test(value))return value;await delay(500)}throw Error('超时：'+label)}
async function api(path,method='GET',body,status=200,headers={}){
 const response=await fetch(base+'/api/v1'+path,{method,redirect:'error',signal:AbortSignal.timeout(20000),headers:{Authorization:auth,'Content-Type':'application/json','X-OnCall-Client':'web',...headers},body:body===undefined?undefined:JSON.stringify(body)})
 assert.equal(response.status,status,method+' '+path);return(await response.json()).data
}
await mkdir(runtime,{recursive:true})
await rm(join(root,'docs/verification/adaptive-diagnosis-real-smoke.json'),{force:true})
const probe=createServer();probe.listen(18097,'127.0.0.1');await once(probe,'listening');await new Promise(resolve=>probe.close(resolve))
try{
 const sha=createHash('sha256').update(await readFile(jar)).digest('hex')
 child=spawn((process.env.JAVA_HOME ? process.env.JAVA_HOME + '/bin/java.exe' : 'java'),['-jar',jar],{cwd:root,env,windowsHide:true,stdio:['ignore','pipe','pipe']})
 let launchError;child.on('error',e=>{launchError=e})
 for(const stream of [child.stdout,child.stderr])stream.on('data',bytes=>{log=(log+bytes).slice(-30000)})
 await poll(async()=>{try{if(launchError)throw launchError;return(await fetch(base+'/actuator/health',{signal:AbortSignal.timeout(2000)})).ok}catch{return false}},Boolean,'服务启动',60000)
 await api('/tool-targets','POST',{service,environment:'dev',displayName:'隔离OnCall自身',enabled:true,provider:'SELF',healthUrl:base+'/actuator/health'},200)
 const accepted=await api('/knowledge/documents','POST',{title,docType:'RUNBOOK',service,environment:'dev',visibility:'SCOPE',filename:'adaptive.md',
 content:'# '+title+'\nJVM heap health 只读排查：检查 query_metrics 堆内存当前观测与 health_check 健康探针，再以 get_deployment 核对版本。没有真实历史窗口时保持待验证。禁止自动执行修复。'},202)
 let doc=await poll(()=>api('/knowledge/documents/'+accepted.docId),v=>v.versions[0].status==='CHUNKED','知识切片')
 await api('/knowledge/documents/'+accepted.docId+'/publish','POST',{versionId:accepted.versionId,expectedVersion:doc.version})
 const now=new Date().toISOString(),nonce=randomUUID()
 const body=JSON.stringify({sourceEventId:runId,status:'FIRING',severity:'SEV2',title,alertName:'JVM_HEAP_HEALTH',service,environment:'dev',cluster:'isolated',namespace:runId,instance:'self',startsAt:now,occurredAt:now})
 const response=await fetch(base+'/api/v1/alerts/webhook/generic-demo',{method:'POST',body,redirect:'error',signal:AbortSignal.timeout(20000),headers:{'Content-Type':'application/json','X-OnCall-Timestamp':now,'X-OnCall-Nonce':nonce,'X-OnCall-Signature':signature(secret,now,nonce,body)}})
 assert.equal(response.status,202)
 const incident=await poll(async()=>(await api('/incidents?service='+service)).items[0],Boolean,'聚合')
 const key=randomUUID(),started=await api('/incidents/'+incident.incidentId+'/diagnoses','POST',{expectedVersion:incident.version},202,{'Idempotency-Key':key})
 const finished=await poll(()=>api('/diagnoses/'+started.sessionId),v=>['COMPLETED','PARTIAL','FAILED','CANCELLED'].includes(v.status),'真实规划与诊断')
 assert.ok(['PARTIAL','COMPLETED'].includes(finished.status),finished.errorCode)
 assert.ok(finished.report)
 assert.equal(finished.promptVersion,'incident-readonly-adaptive-v1')
 assert.equal(finished.provider,'LOCAL')
 const graph=await api('/diagnoses/'+started.sessionId+'/steps'),calls=await api('/diagnoses/'+started.sessionId+'/tool-calls')
 assert.equal(graph.graphVersion,'readonly-adaptive-v1')
 assert.equal(graph.steps.filter(s=>s.node==='PLAN'&&s.status==='COMPLETED').length,1)
 assert.equal(graph.modelReservations,2)
 assert.ok(graph.toolReservations<=6)
 const live=calls.filter(c=>c.tool!=='search_knowledge')
 assert.equal(graph.toolReservations,1+live.length)
 assert.equal(new Set(live.map(c=>c.tool)).size,live.length)
 assert.equal(graph.stepCount,live.length)
 for(const c of live)assert.ok(['query_metrics','query_traces','search_logs','health_check','get_deployment'].includes(c.tool))
 const repeated=await api('/incidents/'+incident.incidentId+'/diagnoses','POST',{expectedVersion:incident.version},202,{'Idempotency-Key':key})
 assert.equal(repeated.sessionId,started.sessionId)
 report={runId,validatedAt:new Date().toISOString(),jarSha256:sha,graphVersion:graph.graphVersion,status:finished.status,promptVersion:finished.promptVersion,
 model:finished.model,modelReservations:graph.modelReservations,toolReservations:graph.toolReservations,stepCount:graph.stepCount,
 tools:live.map(c=>({tool:c.tool,status:c.status,origin:c.origin})),steps:graph.steps.map(s=>({node:s.node,status:s.status})),
 keywordKnowledge:true,vectorRetrieval:false,realLocalPlanner:true,realLocalReport:true,idempotencyVerified:true,notificationEnabled:false,formalDatabaseTouched:false}
}finally{
 if(child&&child.exitCode===null){const ended=once(child,'exit');child.kill();let timer;try{await Promise.race([ended,new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('隔离进程退出超时')),15000)})])}finally{clearTimeout(timer)}assert.ok(child.exitCode!==null||child.signalCode!==null,'隔离进程必须退出')}
 for(const value of [password,secret,env.ONCALL_OPERATOR_PASSWORD])log=log.replaceAll(value,'[REDACTED]')
 await writeFile(join(runtime,'service.log'),log,'utf8')
}
await mkdir(join(root,'docs/verification'),{recursive:true})
await writeFile(join(root,'docs/verification/adaptive-diagnosis-real-smoke.json'),JSON.stringify({...report,cleanupComplete:true},null,2)+'\n','utf8')
console.log('隔离H2真实本地规划与诊断通过，已清理服务，无正式通知。')
