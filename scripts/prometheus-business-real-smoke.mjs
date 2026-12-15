import assert from 'node:assert/strict'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {readFile,writeFile,mkdir,rm} from 'node:fs/promises'
import {randomUUID,randomBytes,createHash} from 'node:crypto'
import {createServer} from 'node:net'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {signature} from './demo-alert.mjs'
const root=fileURLToPath(new URL('..',import.meta.url)),runId=randomUUID().replaceAll('-',''),runtime=join(root,'.local/prometheus-real',runId)
const base='http://127.0.0.1:18101',prom='http://127.0.0.1:19090',demo='http://127.0.0.1:18081',service='oncall-demo-service'
const jar=process.env.ONCALL_ACCEPTANCE_JAR??join(root,'alert-service/.build-monitoring/alert-service-0.1.0-SNAPSHOT-exec.jar')
const passwords={admin:randomBytes(24).toString('hex'),operator:randomBytes(24).toString('hex')},secret=randomBytes(32).toString('hex')
const auth=user=>'Basic '+Buffer.from(user+':'+passwords[user]).toString('base64')
const env={...Object.fromEntries(Object.entries(process.env).filter(([key])=>!/^(ONCALL_|SPRING_|SERVER_PORT)/.test(key))),SERVER_PORT:'18101',SPRING_PROFILES_ACTIVE:'local',
 SPRING_DATASOURCE_URL:'jdbc:h2:file:'+join(runtime,'db').replaceAll('\\','/')+';MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE',SPRING_DATASOURCE_USERNAME:'sa',SPRING_DATASOURCE_PASSWORD:'',
 ONCALL_ADMIN_PASSWORD:passwords.admin,ONCALL_OPERATOR_PASSWORD:passwords.operator,ONCALL_WEBHOOK_SECRET:secret,
 ONCALL_SCOPE_SERVICES:service,ONCALL_SCOPE_ENVIRONMENTS:'dev',ONCALL_MESSAGING_MODE:'local',ONCALL_WORKER_ENABLED:'true',
 ONCALL_NOTIFICATION_ENABLED:'false',ONCALL_KNOWLEDGE_WORKER_ENABLED:'false',ONCALL_VECTOR_ENABLED:'false',ONCALL_VECTOR_WORKER_ENABLED:'false',
 ONCALL_LLM_ENABLED:'false',ONCALL_DIAGNOSIS_WORKER_ENABLED:'false',ONCALL_RECOVERY_WORKER_ENABLED:'true',
 ONCALL_POSTMORTEM_WORKER_ENABLED:'false',ONCALL_TOOLS_ENABLED:'true',ONCALL_TOOLS_ALLOWED_HOSTS:'127.0.0.1'}
const startedAt=new Date().toISOString()
let child,logs='',result,demoToken,faultStarted=false
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms))
async function poll(action,test,label,seconds=90){const end=Date.now()+seconds*1000;while(Date.now()<end){const v=await action();if(test(v))return v;if(child&&child.exitCode!==null)throw Error('隔离应用退出');await delay(500)}throw Error('超时：'+label)}
async function api(path,method='GET',body,user='operator',status=200,key){
 const r=await fetch(base+'/api/v1'+path,{method,redirect:'error',signal:AbortSignal.timeout(20000),headers:{Authorization:auth(user),'Content-Type':'application/json','X-OnCall-Client':'web',...(key?{'Idempotency-Key':key}:{})},body:body===undefined?undefined:JSON.stringify(body)})
 const v=await r.json();assert.equal(r.status,status,method+' '+path+' '+v.code);return v.data
}
async function query(expression){const r=await fetch(prom+'/api/v1/query?query='+encodeURIComponent(expression),{signal:AbortSignal.timeout(5000)});assert.equal(r.status,200);const v=await r.json();assert.equal(v.status,'success');return v.data.result}
async function control(action){const r=await fetch(demo+'/control/'+action,{method:'POST',redirect:'error',signal:AbortSignal.timeout(5000),headers:{'Content-Type':'application/json','X-Demo-Token':demoToken},body:action==='fault'?JSON.stringify({mode:'thread-pressure'}):'{}'});assert.equal(r.status,200,action);return r.json()}
async function alert(status){const now=new Date().toISOString(),nonce=randomUUID(),body=JSON.stringify({sourceEventId:runId,status,severity:'SEV2',title:'真实演示线程压力 '+runId,alertName:'DEMO_THREAD_PRESSURE',service,environment:'dev',cluster:'isolated',namespace:runId,instance:'demo-jvm',startsAt:startedAt,occurredAt:now});const r=await fetch(base+'/api/v1/alerts/webhook/generic-demo',{method:'POST',body,redirect:'error',signal:AbortSignal.timeout(10000),headers:{'Content-Type':'application/json','X-OnCall-Timestamp':now,'X-OnCall-Nonce':nonce,'X-OnCall-Signature':signature(secret,now,nonce,body)}});assert.equal(r.status,202)}
await mkdir(runtime,{recursive:true});await rm(join(root,'docs/verification/prometheus-business-real-smoke.json'),{force:true})
const probe=createServer();probe.listen(18101,'127.0.0.1');await once(probe,'listening');await new Promise(resolve=>probe.close(resolve))
try{
 demoToken=(await readFile(join(root,'.local/demo-service/control-token.txt'),'utf8')).trim()
 assert.ok(demoToken.length>=32)
 await control('recover')
 assert.equal((await fetch(demo+'/api/orders')).status,200)
 await poll(()=>query('up{job="oncall-demo-service"}'),r=>r.length===1&&Number(r[0].value[1])===1,'真实Prometheus抓取')
 const metric='sum(jvm_threads_live_threads{application="'+service+'",environment="dev"})'
 await delay(6000)
 const baselineRows=await query(metric);assert.equal(baselineRows.length,1)
 const baseline=Number(baselineRows[0].value[1]),threshold=baseline+4;assert.ok(baseline>0)
 const sha=createHash('sha256').update(await readFile(jar)).digest('hex')
 child=spawn((process.env.JAVA_HOME ? process.env.JAVA_HOME + '/bin/java.exe' : 'java'),['-jar',jar],{cwd:root,env,windowsHide:true,stdio:['ignore','pipe','pipe']})
 for(const stream of [child.stdout,child.stderr])stream.on('data',b=>{logs=(logs+b).slice(-30000)})
 await poll(async()=>{try{return(await fetch(base+'/actuator/health',{signal:AbortSignal.timeout(2000)})).ok}catch{return false}},Boolean,'隔离应用启动',60)
 await api('/tool-targets','POST',{service,environment:'dev',displayName:'真实Prometheus演示业务',enabled:true,provider:'HTTP',metricsUrl:prom,externalServiceName:service},'admin')
 const rule=await api('/recovery-rules','POST',{name:'演示JVM线程数连续恢复',service,environment:'dev',selector:'THREAD_COUNT',unit:'threads',comparator:'LTE',threshold,windowSeconds:30,sampleIntervalSeconds:30,minCoverage:1,maxSampleAgeSeconds:60,validSeconds:300,enabled:true},'admin')
 await control('fault');faultStarted=true
 assert.equal((await fetch(demo+'/api/orders')).status,503)
 const faulty=await poll(()=>query(metric),r=>r.length&&Number(r[0].value[1])>threshold,'真实线程数升高')
 await alert('FIRING')
 let incident=await poll(async()=>(await api('/incidents?service='+service)).items[0],Boolean,'告警聚合')
 const approval=await api('/approvals','POST',{incidentId:incident.incidentId,expectedIncidentVersion:incident.version,title:'人工检查演示线程压力',solutionProposal:'仅在隔离演示服务显式解除故障，OnCall不执行修复',assigneeId:'operator',purpose:'PRIMARY',riskLevel:'LOW'},'operator',200,randomUUID())
 const approved=await api('/approvals/'+approval.approvalId+'/decisions','POST',{action:'APPROVE',expectedVersion:approval.version,reason:'确认受控演示范围'},'admin',200,randomUUID())
 let order=await api('/work-orders','POST',{approvalId:approved.approvalId,approvedVersion:approved.approvedVersion},'operator',200,randomUUID())
 const action=async(body,user='operator')=>{order=await api('/work-orders/'+order.workOrderId+'/actions','POST',{expectedVersion:order.version,...body},user,200,randomUUID())}
 await action({action:'ASSIGN',assigneeId:'operator',reason:'分配演示调查'},'admin')
 await action({action:'START',reason:'检查真实线程指标'})
 const submit=async()=>action({action:'SUBMIT_FOR_VERIFICATION',reason:'记录人工演示处置等待验证',actualActions:'显式人工操作演示服务开关，未执行生产命令',actionResult:'由真实Prometheus连续采样验证',evidence:'真实JVM线程数，阈值'+threshold,performedAt:new Date().toISOString()})
 const runCheck=async()=>{const key=randomUUID(),body={ruleId:rule.ruleId,expectedWorkOrderVersion:order.version},c=await api('/work-orders/'+order.workOrderId+'/recovery-checks','POST',body,'operator',200,key);const completed=await poll(()=>api('/recovery-checks/'+c.checkId),v=>['COMPLETED','FAILED'].includes(v.status),'恢复判定');const repeated=await api('/work-orders/'+order.workOrderId+'/recovery-checks','POST',body,'operator',200,key);assert.equal(repeated.checkId,c.checkId);return completed}
 await submit();console.log('故障持续，等待30秒真实连续窗口验证FAIL。');await delay(32000)
 const failed=await runCheck();assert.equal(failed.result,'FAIL',failed.errorCode)
 await api('/work-orders/'+order.workOrderId+'/recovery-actions','POST',{action:'RESOLVE',expectedVersion:order.version,checkId:failed.checkId,reason:'验证失败不得恢复',customerImpact:'本机受控演示',resolvedAt:failed.windowEnd},'operator',409,randomUUID())
 await action({action:'RETURN_TO_PROGRESS',reason:'连续指标仍异常，继续人工调查'})
 await control('recover');faultStarted=false
 assert.equal((await fetch(demo+'/api/orders')).status,200)
 await poll(()=>query(metric),r=>r.length&&Number(r[0].value[1])<=threshold,'真实线程恢复')
 await submit();await alert('RESOLVED')
 console.log('线程已恢复，等待30秒真实连续窗口验证PASS。');await delay(32000)
 const passed=await runCheck();assert.equal(passed.result,'PASS',passed.errorCode);assert.equal(passed.observations.length,2)
 assert.ok(passed.observations.every(x=>x.origin==='REAL_REMOTE'&&x.unit==='threads'&&x.value<=threshold))
 const closure={checkId:passed.checkId,reason:'真实演示指标连续恢复',customerImpact:'仅本机演示，无真实客户',resolvedAt:passed.windowEnd}
 for(const action of ['RESOLVE','CLOSE'])order=await api('/work-orders/'+order.workOrderId+'/recovery-actions','POST',{...closure,action,expectedVersion:order.version},'operator',200,randomUUID())
 incident=await api('/incidents/'+incident.incidentId)
 for(const action of ['START_INVESTIGATION','MARK_MITIGATED'])incident=await api('/incidents/'+incident.incidentId+'/transitions','POST',{action,expectedVersion:incident.version,reason:'人工确认演示业务恢复'},'operator')
 for(const action of ['RESOLVE','CLOSE'])incident=await api('/incidents/'+incident.incidentId+'/recovery-actions','POST',{...closure,action,expectedVersion:incident.version},'operator',200,randomUUID())
 result={runId,validatedAt:new Date().toISOString(),jarSha256:sha,realPrometheus:true,realJvmMetrics:true,service,baselineThreadCount:baseline,threshold,faultThreadCount:Number(faulty[0].value[1]),
 failure:{result:failed.result,errorCode:failed.errorCode,samples:failed.observations},recovery:{result:passed.result,samples:passed.observations},workOrderStatus:order.status,incidentStatus:incident.status,failCannotResolve:true,idempotencyVerified:true,
 monitoringMock:false,productionBusiness:false,controlledDemo:true,notificationEnabled:false,formalDatabaseTouched:false,automaticRepairByOnCall:false}
}finally{
 if(faultStarted&&demoToken){try{await control('recover')}catch(error){console.log('演示故障恢复失败，需检查本机演示服务');}}
 if(child&&child.exitCode===null){const end=once(child,'exit');child.kill();let timer;try{await Promise.race([end,new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('隔离服务退出超时')),15000)})])}finally{clearTimeout(timer)}assert.ok(child.exitCode!==null||child.signalCode!==null)}
 for(const value of [...Object.values(passwords),secret,demoToken??''])if(value)logs=logs.replaceAll(value,'[REDACTED]')
 await writeFile(join(runtime,'service.log'),logs,'utf8')
}
await mkdir(join(root,'docs/verification'),{recursive:true});await writeFile(join(root,'docs/verification/prometheus-business-real-smoke.json'),JSON.stringify({...result,cleanupComplete:true},null,2)+'\n','utf8')
console.log('真实Prometheus/JVM故障FAIL→恢复PASS→工单及Incident关闭验收通过，无正式通知。')
