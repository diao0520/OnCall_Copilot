import assert from 'node:assert/strict'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {readFile,writeFile,mkdir,rm} from 'node:fs/promises'
import {randomUUID,randomBytes,createHash} from 'node:crypto'
import {createServer} from 'node:net'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {signature} from './demo-alert.mjs'
const root=fileURLToPath(new URL('..',import.meta.url)),runId=randomUUID().replaceAll('-','')
const runtime=join(root,'.local/tickets-real',runId),base='http://127.0.0.1:18098'
const jar=join(root,'alert-service/.build-tickets/alert-service-0.1.0-SNAPSHOT-exec.jar')
const pass=randomBytes(24).toString('hex'),operatorPass=randomBytes(24).toString('hex'),secret=randomBytes(32).toString('hex')
const authentication=user=>'Basic '+Buffer.from(user+':'+(user==='admin'?pass:operatorPass)).toString('base64')
const inherited=Object.fromEntries(Object.entries(process.env).filter(([key])=>!/^(ONCALL_|SPRING_|SERVER_PORT)/.test(key)))
const env={...inherited,SERVER_PORT:'18098',SPRING_PROFILES_ACTIVE:'local',SPRING_DATASOURCE_URL:'jdbc:h2:file:'+join(runtime,'db').replaceAll('\\','/')+';MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE',
 SPRING_DATASOURCE_USERNAME:'sa',SPRING_DATASOURCE_PASSWORD:'',ONCALL_ADMIN_PASSWORD:pass,ONCALL_OPERATOR_PASSWORD:operatorPass,
 ONCALL_WEBHOOK_SECRET:secret,ONCALL_SCOPE_SERVICES:'order-service',ONCALL_SCOPE_ENVIRONMENTS:'dev',ONCALL_MESSAGING_MODE:'local',
 ONCALL_WORKER_ENABLED:'true',ONCALL_NOTIFICATION_ENABLED:'false',ONCALL_KNOWLEDGE_WORKER_ENABLED:'false',
 ONCALL_VECTOR_ENABLED:'false',ONCALL_VECTOR_WORKER_ENABLED:'false',ONCALL_LLM_ENABLED:'false',ONCALL_DIAGNOSIS_WORKER_ENABLED:'false',ONCALL_TOOLS_ENABLED:'false'}
let child,log='',result
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms))
async function poll(action,test,label){const until=Date.now()+60000;while(Date.now()<until){const value=await action();if(test(value))return value;if(child?.exitCode!==null)throw Error('隔离应用提前退出');await delay(300)}throw Error('超时：'+label)}
async function api(path,method='GET',body,user='operator',status=200,key){
 const response=await fetch(base+'/api/v1'+path,{method,redirect:'error',signal:AbortSignal.timeout(20000),headers:{Authorization:authentication(user),'Content-Type':'application/json','X-OnCall-Client':'web',...(key?{'Idempotency-Key':key}:{})},body:body===undefined?undefined:JSON.stringify(body)})
 const parsed=await response.json();assert.equal(response.status,status,method+' '+path+': '+parsed.code);return parsed.data
}
await mkdir(runtime,{recursive:true});await rm(join(root,'docs/verification/tickets-real-smoke.json'),{force:true})
const probe=createServer();probe.listen(18098,'127.0.0.1');await once(probe,'listening');await new Promise(resolve=>probe.close(resolve))
try{
 const sha=createHash('sha256').update(await readFile(jar)).digest('hex')
 child=spawn((process.env.JAVA_HOME ? process.env.JAVA_HOME + '/bin/java.exe' : 'java'),['-jar',jar],{cwd:root,env,windowsHide:true,stdio:['ignore','pipe','pipe']})
 for(const stream of [child.stdout,child.stderr])stream.on('data',b=>{log=(log+b).slice(-30000)})
 await poll(async()=>{try{return(await fetch(base+'/actuator/health',{signal:AbortSignal.timeout(2000)})).ok}catch{return false}},Boolean,'启动')
 const now=new Date().toISOString(),nonce=randomUUID(),title='审批工单隔离验证 '+runId
 const body=JSON.stringify({sourceEventId:runId,status:'FIRING',severity:'SEV2',title,alertName:'TICKET_REVIEW',service:'order-service',environment:'dev',cluster:'isolated',namespace:runId,instance:'order-demo',startsAt:now,occurredAt:now})
 const webhook=await fetch(base+'/api/v1/alerts/webhook/generic-demo',{method:'POST',body,redirect:'error',signal:AbortSignal.timeout(10000),headers:{'Content-Type':'application/json','X-OnCall-Timestamp':now,'X-OnCall-Nonce':nonce,'X-OnCall-Signature':signature(secret,now,nonce,body)}})
 assert.equal(webhook.status,202)
 let incident=await poll(async()=>(await api('/incidents?service=order-service')).items[0],Boolean,'Incident聚合')
 const capabilities=await api('/ticket-capabilities');assert.equal(capabilities.canApprove,false)
 const draft={incidentId:incident.incidentId,expectedIncidentVersion:incident.version,title:'人工确认连接池排查',solutionProposal:'人工检查连接池观测和配置，平台不自动执行命令。',assigneeId:'operator',purpose:'PRIMARY',riskLevel:'LOW'}
 const requestKey=randomUUID()
 const approval=await api('/approvals','POST',draft,'operator',200,requestKey)
 const again=await api('/approvals','POST',draft,'operator',200,requestKey);assert.equal(again.approvalId,approval.approvalId)
 const decision={action:'APPROVE',expectedVersion:approval.version,reason:'确认人工处置范围和责任人'}
 await api('/approvals/'+approval.approvalId+'/decisions','POST',decision,'operator',403,randomUUID())
 const approved=await api('/approvals/'+approval.approvalId+'/decisions','POST',decision,'admin',200,randomUUID())
 assert.equal(approved.status,'APPROVED');assert.equal(approved.executionStatus,'NOT_STARTED')
 assert.equal((await api('/incidents/'+incident.incidentId+'/work-orders')).length,0)
 const execution={approvalId:approval.approvalId,approvedVersion:approved.approvedVersion}
 const work=await Promise.all([api('/work-orders','POST',execution,'operator',200,randomUUID()),api('/work-orders','POST',execution,'operator',200,randomUUID())])
 assert.equal(work[0].workOrderId,work[1].workOrderId)
 let order=work[0]
 assert.equal((await api('/incidents/'+incident.incidentId+'/work-orders')).length,1)
 const action=async(payload,user='operator')=>{order=await api('/work-orders/'+order.workOrderId+'/actions','POST',{expectedVersion:order.version,...payload},user,200,randomUUID())}
 await action({action:'ASSIGN',assigneeId:'operator',reason:'分配值班人员'},'admin')
 await action({action:'START',reason:'开始人工调查'})
 await action({action:'SUBMIT_FOR_VERIFICATION',reason:'记录人工处置，等待恢复验证',actualActions:'人工核对并记录测试环境连接池容量',actionResult:'已完成处置记录，恢复状态待验证',evidence:'隔离验收人工记录',performedAt:new Date().toISOString()})
 assert.equal(order.status,'WAITING_VERIFY')
 await api('/work-orders/'+order.workOrderId+'/actions','POST',{action:'CLOSE',expectedVersion:order.version,reason:'尝试关闭'},'admin',409,randomUUID())
 const history=await api('/work-orders/'+order.workOrderId+'/history');assert.ok(history.length>=4)
 const finalApproval=await api('/approvals/'+approval.approvalId);assert.equal(finalApproval.executionStatus,'SUCCEEDED')
 result={runId,validatedAt:new Date().toISOString(),jarSha256:sha,requestIdempotency:true,operatorCannotApprove:true,approvalDoesNotCreate:true,concurrentExecutionSingleTicket:true,
 finalStatus:order.status,historyEntries:history.length,closeWithoutVerificationDenied:true,notificationEnabled:false,formalDatabaseTouched:false,automaticCommandsExecuted:false}
}finally{
 if(child&&child.exitCode===null){const ended=once(child,'exit');child.kill();let timer;try{await Promise.race([ended,new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('隔离进程退出超时')),15000)})])}finally{clearTimeout(timer)}assert.ok(child.exitCode!==null||child.signalCode!==null)}
 for(const value of [pass,operatorPass,secret])log=log.replaceAll(value,'[REDACTED]')
 await writeFile(join(runtime,'service.log'),log,'utf8')
}
await mkdir(join(root,'docs/verification'),{recursive:true})
await writeFile(join(root,'docs/verification/tickets-real-smoke.json'),JSON.stringify({...result,cleanupComplete:true},null,2)+'\n','utf8')
console.log('人工审批与幂等工单隔离HTTP验收通过，已清理服务，未发送正式通知。')
