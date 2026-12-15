import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { parseEnv } from 'node:util'
import { randomBytes, randomUUID } from 'node:crypto'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
const root=fileURLToPath(new URL('..',import.meta.url)), fixturePort=18088
const settings=parseEnv(await readFile(join(root,'.local','.env'),'utf8'))
const runId=randomUUID().replaceAll('-',''), service='vector-contract-'+runId
const password=randomBytes(24).toString('hex'), collection='contract_'+runId
const base='http://127.0.0.1:18087',auth='Basic '+Buffer.from('admin:'+password).toString('base64')
const environment={...process.env,...settings,SERVER_PORT:'18087',SPRING_PROFILES_ACTIVE:'mysql',ONCALL_MESSAGING_MODE:'local',ONCALL_WORKER_ENABLED:'false',ONCALL_NOTIFICATION_ENABLED:'false',ONCALL_ADMIN_PASSWORD:password,ONCALL_VECTOR_ENABLED:'true',ONCALL_EMBEDDING_PROVIDER:'CUSTOM',ONCALL_VECTOR_WORKER_ENABLED:'true',ONCALL_EMBEDDING_ENDPOINT:'http://127.0.0.1:'+fixturePort+'/v1/embeddings',ONCALL_EMBEDDING_MODEL:'CONTRACT_FIXTURE_NOT_A_REAL_MODEL',ONCALL_EMBEDDING_DIMENSION:'3',ONCALL_EMBEDDING_REVISION:'contract-v1',ONCALL_MILVUS_ENDPOINT:'http://127.0.0.1:'+fixturePort,ONCALL_MILVUS_COLLECTION:collection,SPRING_DATASOURCE_URL:settings.ONCALL_DB_URL,SPRING_DATASOURCE_USERNAME:settings.ONCALL_DB_USER,SPRING_DATASOURCE_PASSWORD:settings.ONCALL_DB_PASSWORD}
delete environment.SPRING_APPLICATION_JSON
const entries=new Map();let created=false,failEmbedding=false,embeddingCalls=0,vectorSearches=0,docId,app,log=''
const server=createServer(async(req,res)=>{try{
 let raw='';for await(const part of req){raw+=part;if(raw.length>1024*1024)throw Error('size')}
 const body=JSON.parse(raw),route=req.url
 const reply=data=>{res.writeHead(200,{'Content-Type':'application/json'});res.end(JSON.stringify(data))}
 if(route==='/v1/embeddings'){
  embeddingCalls++;if(failEmbedding){res.writeHead(503);res.end('{}');return}
  assert.equal(body.model,'CONTRACT_FIXTURE_NOT_A_REAL_MODEL')
  reply({data:body.input.map((_,index)=>({index,embedding:[1,0,0]}))});return
 }
 assert.equal(body.collectionName,collection)
 switch(route){
  case '/v2/vectordb/collections/has':reply({code:0,data:{has:created}});break
  case '/v2/vectordb/collections/create':assert.equal(body.dimension,3);created=true;reply({code:0,data:{}});break
  case '/v2/vectordb/collections/describe':reply({code:0,data:{collectionName:collection,autoId:false,enableDynamicField:true,fields:[{name:'id',primaryKey:true,type:'VarChar',autoId:false},{name:'vector',type:'FloatVector',params:[{key:'dim',value:'3'}]}],indexes:[{fieldName:'vector',metricType:'COSINE'}]}});break
  case '/v2/vectordb/entities/upsert':for(const item of body.data){assert.equal(item.vector.length,3);entries.set(item.id,item)}reply({code:0,data:{upsertCount:body.data.length}});break
  case '/v2/vectordb/entities/search':{
   vectorSearches++;assert.match(body.filter,/^id in \[/);const allowed=[...body.filter.matchAll(/"([a-f0-9-]{36})"/g)].map(m=>m[1]);assert.ok(allowed.length>0);reply({code:0,data:allowed.filter(id=>entries.has(id)).slice(0,body.limit).map(id=>({id,distance:0.9}))});break
  }
  case '/v2/vectordb/entities/delete':{const id=/"([a-f0-9-]{36})"/.exec(body.filter)[1];for(const [key,value]of entries)if(value.version_id===id)entries.delete(key);reply({code:0,data:{deleteCount:1}});break}
  default:res.writeHead(404);res.end('{}')
 }
}catch{res.writeHead(500);res.end('{}')}})
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms))
async function poll(action,test,label){for(let i=0;i<100;i++){const value=await action();if(test(value))return value;await delay(200)}throw Error('超时：'+label)}
async function api(path,method='GET',body,status=200){const response=await fetch(base+'/api/v1'+path,{method,headers:{Authorization:auth,'Content-Type':'application/json','X-OnCall-Client':'web'},body:body?JSON.stringify(body):undefined,signal:AbortSignal.timeout(10000)});assert.equal(response.status,status,path);return(await response.json()).data}
async function search(strategy,allowFallback=true,status=200){return api('/knowledge/search','POST',{query:'HikariPool',service,environment:'dev',strategy,allowFallback,limit:5},status)}
try{
 server.listen(fixturePort,'127.0.0.1');await once(server,'listening')
 app=spawn(join(process.env.JAVA_HOME,'bin/java.exe'),['-jar',join(root,'alert-service/.build-vector/alert-service-0.1.0-SNAPSHOT-exec.jar')],{cwd:root,env:environment,windowsHide:true,stdio:['ignore','pipe','pipe']})
 for(const stream of [app.stdout,app.stderr])stream.on('data',value=>log=(log+value).slice(-20000))
 await poll(async()=>{if(app.exitCode!==null){for(const [k,v]of Object.entries(environment))if(/PASSWORD|SECRET|TOKEN|WEBHOOK/i.test(k)&&v)log=log.replaceAll(v,'[REDACTED]');throw Error(log)}try{return(await fetch(base+'/actuator/health')).ok}catch{return false}},Boolean,'应用启动')
 const capabilities=await api('/knowledge/retrieval-capabilities');assert.equal(capabilities.vectorEnabled,true)
 const accepted=await api('/knowledge/documents','POST',{title:'协议契约测试 '+runId,docType:'RUNBOOK',service,environment:'dev',visibility:'SCOPE',filename:'contract.md',content:'# HikariPool\nThis is protocol fixture text, not a real model quality evaluation.'},202);docId=accepted.docId
 let doc=await poll(()=>api('/knowledge/documents/'+docId),d=>d.versions[0].status==='CHUNKED','切片')
 doc=await api('/knowledge/documents/'+docId+'/publish','POST',{versionId:accepted.versionId,expectedVersion:doc.version})
 const index=await api('/knowledge/documents/'+docId+'/vector-index','POST',{versionId:accepted.versionId,expectedVersion:doc.version},202)
 const ready=await poll(()=>api('/knowledge/vector-indexes/'+index.indexId),i=>i.status==='READY'||i.status==='FAILED','协议索引')
 assert.equal(ready.status,'READY');assert.equal(ready.dimension,3);assert.equal(ready.embeddingModel,'CONTRACT_FIXTURE_NOT_A_REAL_MODEL')
 const dense=await search('DENSE',false);assert.equal(dense.strategy,'DENSE_V1');assert.equal(dense.items[0].docId,docId);assert.equal(dense.items[0].versionId,accepted.versionId)
 const hybrid=await search('HYBRID',false);assert.equal(hybrid.strategy,'HYBRID_RRF_V1');assert.ok(hybrid.items[0].score>0&&hybrid.items[0].score<1);assert.equal(hybrid.items[0].keywordRank,1);assert.equal(hybrid.items[0].denseRank,1)
 failEmbedding=true;const fallback=await search('HYBRID');assert.equal(fallback.strategy,'KEYWORD_V1');assert.equal(fallback.degraded,true);await search('DENSE',false,503);failEmbedding=false
 assert.equal((await api('/knowledge/retrieval-sessions/'+dense.retrievalSessionId)).items.length,1)
 doc=await api('/knowledge/documents/'+docId);await api('/knowledge/documents/'+docId+'?expectedVersion='+doc.version,'DELETE',undefined,202);docId=null
 assert.equal((await api('/knowledge/retrieval-sessions/'+dense.retrievalSessionId)).items.length,0)
 await poll(async()=>entries.size,size=>size===0,'删除补偿')
 const report={kind:'LOCAL_HTTP_CONTRACT_FIXTURE_NOT_REAL_MODEL_OR_MILVUS',realMySql:true,embeddingCalls,vectorSearches,vectorReady:true,dense:true,hybridRrf:true,explicitFallback:true,strictFailure503:true,sessionPermissionRecheck:true,deleteCleanup:true,realProviderValidated:false}
 await mkdir(join(root,'docs/verification'),{recursive:true});await writeFile(join(root,'docs/verification/vector-contract-smoke.json'),JSON.stringify(report,null,2)+'\n')
 console.log('本地HTTP协议契约联调通过：真实MySQL索引任务、Dense/Hybrid、降级、引用复核和删除补偿；未使用真实模型或Milvus。')
}finally{
 const errors=[]
 if(docId)try{const doc=await api('/knowledge/documents/'+docId);await api('/knowledge/documents/'+docId+'?expectedVersion='+doc.version,'DELETE',undefined,202)}catch{errors.push('fixture document')}
 if(app&&app.exitCode===null)try{const ended=once(app,'exit');app.kill();await ended}catch{errors.push('fixture app')}
 server.closeAllConnections();await new Promise(resolve=>server.close(resolve))
 if(errors.length)throw Error('测试清理待处理：'+errors.join(','))
}
