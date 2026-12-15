import assert from 'node:assert/strict'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {readFile,writeFile,mkdir,rm} from 'node:fs/promises'
import {randomUUID,randomBytes,createHash} from 'node:crypto'
import {createServer} from 'node:net'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {signature} from './demo-alert.mjs'
const root=fileURLToPath(new URL('..',import.meta.url)),runId=randomUUID().replaceAll('-',''),runtime=join(root,'.local/recovery-real',runId)
const base='http://127.0.0.1:18099',jar=join(root,'alert-service/.build-recovery/alert-service-0.1.0-SNAPSHOT-exec.jar')
const passwords={admin:randomBytes(24).toString('hex'),operator:randomBytes(24).toString('hex')},secret=randomBytes(32).toString('hex')
const auth=user=>'Basic '+Buffer.from(user+':'+passwords[user]).toString('base64')
const env={...Object.fromEntries(Object.entries(process.env).filter(([key])=>!/^(ONCALL_|SPRING_|SERVER_PORT)/.test(key))),SERVER_PORT:'18099',SPRING_PROFILES_ACTIVE:'local',
 SPRING_DATASOURCE_URL:'jdbc:h2:file:'+join(runtime,'db').replaceAll('\\','/')+';MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE',SPRING_DATASOURCE_USERNAME:'sa',SPRING_DATASOURCE_PASSWORD:'',
 ONCALL_ADMIN_PASSWORD:passwords.admin,ONCALL_OPERATOR_PASSWORD:passwords.operator,ONCALL_WEBHOOK_SECRET:secret,
 ONCALL_SCOPE_SERVICES:'oncall-alert-service',ONCALL_SCOPE_ENVIRONMENTS:'dev',ONCALL_MESSAGING_MODE:'local',ONCALL_WORKER_ENABLED:'true',
 ONCALL_NOTIFICATION_ENABLED:'false',ONCALL_KNOWLEDGE_WORKER_ENABLED:'false',ONCALL_VECTOR_ENABLED:'false',ONCALL_VECTOR_WORKER_ENABLED:'false',
 ONCALL_LLM_ENABLED:'false',ONCALL_DIAGNOSIS_WORKER_ENABLED:'false',ONCALL_RECOVERY_WORKER_ENABLED:'true',ONCALL_TOOLS_ENABLED:'true',ONCALL_TOOLS_SELF_ENVIRONMENT:'dev'}
const signalStartedAt=new Date().toISOString()
let child,log='',result
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms))
async function poll(action,test,label,seconds=60){const end=Date.now()+seconds*1000;while(Date.now()<end){const v=await action();if(test(v))return v;if(child&&child.exitCode!==null)throw Error('隔离服务提前退出');await delay(300)}throw Error('超时：'+label)}
async function api(path,method='GET',body,user='operator',status=200,key){
 const r=await fetch(base+'/api/v1'+path,{method,redirect:'error',signal:AbortSignal.timeout(20000),headers:{Authorization:auth(user),'Content-Type':'application/json','X-OnCall-Client':'web',...(key?{'Idempotency-Key':key}:{})},body:body===undefined?undefined:JSON.stringify(body)})
 const v=await r.json();assert.equal(r.status,status,method+' '+path+' '+v.code);return v.data
}
async function alert(status){
 const now=new Date().toISOString(),nonce=randomUUID(),body=JSON.stringify({sourceEventId:runId,status,severity:'SEV2',title:'恢复验证隔离SELF '+runId,alertName:'RECOVERY_SELF',service:'oncall-alert-service',environment:'dev',cluster:'isolated',namespace:runId,instance:'self',startsAt:signalStartedAt,occurredAt:now})
 const r=await fetch(base+'/api/v1/alerts/webhook/generic-demo',{method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),body,headers:{'Content-Type':'application/json','X-OnCall-Timestamp':now,'X-OnCall-Nonce':nonce,'X-OnCall-Signature':signature(secret,now,nonce,body)}});assert.equal(r.status,202)
}
await mkdir(runtime,{recursive:true});await rm(join(root,'docs/verification/recovery-real-smoke.json'),{force:true})
const probe=createServer();probe.listen(18099,'127.0.0.1');await once(probe,'listening');await new Promise(resolve=>probe.close(resolve))
try{
 const sha=createHash('sha256').update(await readFile(jar)).digest('hex')
 child=spawn((process.env.JAVA_HOME ? process.env.JAVA_HOME + '/bin/java.exe' : 'java'),['-jar',jar],{cwd:root,env,windowsHide:true,stdio:['ignore','pipe','pipe']})
 for(const stream of [child.stdout,child.stderr])stream.on('data',b=>{log=(log+b).slice(-30000)})
 await poll(async()=>{try{return(await fetch(base+'/actuator/health',{signal:AbortSignal.timeout(2000)})).ok}catch{return false}},Boolean,'启动')
 await api('/tool-targets','POST',{service:'oncall-alert-service',environment:'dev',displayName:'真实SELF恢复验证',enabled:true,provider:'SELF',healthUrl:base+'/actuator/health'},'admin')
 const rule=await api('/recovery-rules','POST',{name:'SELF不能证明历史恢复',service:'oncall-alert-service',environment:'dev',selector:'HEAP_USED_BYTES',unit:'bytes',comparator:'LTE',threshold:10000000000,windowSeconds:30,sampleIntervalSeconds:30,minCoverage:1,maxSampleAgeSeconds:60,validSeconds:120,enabled:true},'admin')
 await alert('FIRING')
 let incident=await poll(async()=>(await api('/incidents?service=oncall-alert-service')).items[0],Boolean,'聚合')
 const approval=await api('/approvals','POST',{incidentId:incident.incidentId,expectedIncidentVersion:incident.version,title:'人工处置记录',solutionProposal:'记录人工检查，等待真实监控验证',assigneeId:'operator',purpose:'PRIMARY',riskLevel:'LOW'},'operator',200,randomUUID())
 const approved=await api('/approvals/'+approval.approvalId+'/decisions','POST',{action:'APPROVE',expectedVersion:approval.version,reason:'确认只读验证范围'},'admin',200,randomUUID())
 let order=await api('/work-orders','POST',{approvalId:approved.approvalId,approvedVersion:approved.approvedVersion},'operator',200,randomUUID())
 const act=async(body,user='operator')=>{order=await api('/work-orders/'+order.workOrderId+'/actions','POST',{expectedVersion:order.version,...body},user,200,randomUUID())}
 await act({action:'ASSIGN',assigneeId:'operator',reason:'安排值班人员'},'admin')
 await act({action:'START',reason:'开始人工检查'})
 await act({action:'SUBMIT_FOR_VERIFICATION',reason:'仅记录人工处置',actualActions:'人工检查本地应用状态并记录',actionResult:'尚无历史监控恢复证据',evidence:'隔离SELF记录',performedAt:new Date().toISOString()})
 await alert('RESOLVED')
 console.log('等待30秒真实观察窗口；SELF快照仍应UNKNOWN。')
 await delay(31000)
 const key=randomUUID(),body={ruleId:rule.ruleId,expectedWorkOrderVersion:order.version}
 const check=await api('/work-orders/'+order.workOrderId+'/recovery-checks','POST',body,'operator',200,key)
 const final=await poll(()=>api('/recovery-checks/'+check.checkId),v=>['COMPLETED','FAILED','CANCELLED'].includes(v.status),'验证终态')
 assert.equal(final.result,'UNKNOWN');assert.equal(final.status,'COMPLETED')
 const repeated=await api('/work-orders/'+order.workOrderId+'/recovery-checks','POST',body,'operator',200,key);assert.equal(repeated.checkId,check.checkId)
 await api('/work-orders/'+order.workOrderId+'/recovery-actions','POST',{action:'RESOLVE',expectedVersion:order.version,checkId:check.checkId,reason:'尝试恢复',customerImpact:'隔离演示，无真实客户',resolvedAt:final.windowEnd},'operator',409,randomUUID())
 const unchanged=await api('/work-orders/'+order.workOrderId);assert.equal(unchanged.status,'WAITING_VERIFY')
 result={runId,validatedAt:new Date().toISOString(),jarSha256:sha,realSelfSource:true,windowSeconds:30,waitedFullWindow:true,status:final.status,result:final.result,errorCode:final.errorCode,idempotencyVerified:true,unknownCannotResolve:true,workOrderStatus:unchanged.status,notificationsEnabled:false,formalDatabaseTouched:false,realRemotePassVerified:false}
}finally{
 if(child&&child.exitCode===null){const end=once(child,'exit');child.kill();let timer;try{await Promise.race([end,new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('隔离服务退出超时')),15000)})])}finally{clearTimeout(timer)}assert.ok(child.exitCode!==null||child.signalCode!==null)}
 for(const value of [...Object.values(passwords),secret])log=log.replaceAll(value,'[REDACTED]')
 await writeFile(join(runtime,'service.log'),log,'utf8')
}
await mkdir(join(root,'docs/verification'),{recursive:true});await writeFile(join(root,'docs/verification/recovery-real-smoke.json'),JSON.stringify({...result,cleanupComplete:true},null,2)+'\n','utf8')
console.log('真实SELF恢复验证UNKNOWN且拒绝关闭已通过，隔离服务已清理。')
