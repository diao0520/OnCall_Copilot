import assert from 'node:assert/strict'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {createServer} from 'node:net'
import {readFile,writeFile,mkdir,access} from 'node:fs/promises'
import {randomBytes,randomUUID,createHash} from 'node:crypto'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
const root=fileURLToPath(new URL('..',import.meta.url)),runtime=join(root,'.local/http-monitoring-real',randomUUID())
const binaryRoot=process.env.ONCALL_SMOKE_PROMETHEUS_DIR??join(root,'.local/monitoring/prometheus/prometheus-3.16.0.windows-amd64')
const promExe=join(binaryRoot,'prometheus.exe'),promtool=join(binaryRoot,'promtool.exe')
const java=process.env.JAVA_HOME?join(process.env.JAVA_HOME,'bin/java.exe'):'D:/Java/jdk-21.0.12/bin/java.exe'
const prom='http://127.0.0.1:19092',demo='http://127.0.0.1:18083',token=randomBytes(32).toString('hex'),children=[],logs=new Map()
const report={validatedAt:new Date().toISOString(),status:'BLOCKED',realPrometheus:false,controlledDemo:true,productionBusiness:false,mock:false,scrapeIntervalSeconds:1,rateWindowSeconds:60,ports:{prometheus:19092,demo:18083},notificationEnabled:false,formalDatabaseTouched:false,onCallConnectorValidated:false,automatedAlertIngestionValidated:false,skywalkingValidated:false,lokiValidated:false}
const delay=ms=>new Promise(r=>setTimeout(r,ms)),sha=data=>createHash('sha256').update(data).digest('hex')
const labels='application="oncall-demo-service",environment="dev",uri!~"/actuator(/.*)?|/metrics|/health|/healthz"',total='sum(rate(http_server_requests_seconds_count{'+labels+'}[1m]))'
const expressions={HTTP_REQUEST_RATE:total,HTTP_ERROR_RATIO:'((sum(rate(http_server_requests_seconds_count{'+labels+',status=~"5.."}[1m])) or (0 * '+total+')) / '+total+') and ('+total+' > 0)',HTTP_P99_LATENCY_MS:'1000 * histogram_quantile(0.99, sum by (le) (rate(http_server_requests_seconds_bucket{'+labels+'}[1m])))'}
let traffic=false,trafficTask,trafficError,faulted=false,failure
function start(name,exe,args,env=process.env){const c=spawn(exe,args,{cwd:root,env,windowsHide:true,stdio:['ignore','pipe','pipe']});c.spawnError=null;c.on('error',e=>{c.spawnError=e});children.push({name,c});logs.set(name,'');for(const stream of[c.stdout,c.stderr])stream.on('data',b=>logs.set(name,(logs.get(name)+b).slice(-30000)));return c}
function check(){for(const{name,c}of children)if(c.spawnError||c.exitCode!==null||c.signalCode!==null)throw Error(name+' process exited or could not start')}
async function free(port){const s=createServer(),ready=once(s,'listening');s.listen(port,'127.0.0.1');try{await ready}finally{if(s.listening)await new Promise(r=>s.close(r))}}
async function poll(action,test,label,seconds=30){const end=Date.now()+seconds*1000;while(Date.now()<end){check();const v=await action();if(test(v))return v;await delay(500)}throw Error('Timed out: '+label)}
async function query(expr){const r=await fetch(prom+'/api/v1/query?query='+encodeURIComponent(expr),{redirect:'error',signal:AbortSignal.timeout(5000)});assert.equal(r.status,200);const v=await r.json();assert.equal(v.status,'success');return v.data.result}
async function metrics(){const result={};for(const[key,expr]of Object.entries(expressions)){const rows=await query(expr);assert.equal(rows.length,1,key+' series count');const[t,raw]=rows[0].value,value=Number(raw);assert.ok(Number.isFinite(value)&&value>=0,key+' valid numeric value');result[key]={value,observedAt:new Date(t*1000).toISOString(),origin:'REAL_REMOTE',unit:key==='HTTP_REQUEST_RATE'?'requests/s':key==='HTTP_ERROR_RATIO'?'ratio':'ms'}}assert.ok(result.HTTP_ERROR_RATIO.value<=1);return result}
async function control(action){const r=await fetch(demo+'/control/'+action,{method:'POST',redirect:'error',signal:AbortSignal.timeout(3000),headers:{'Content-Type':'application/json','X-Demo-Token':token},body:'{}'});assert.equal(r.status,200);return r.json()}
async function stop(c){if(c.exitCode!==null||c.signalCode!==null||c.spawnError)return;const ended=once(c,'exit');c.kill();let timer;try{await Promise.race([ended,new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('Child cleanup timed out')),10000)})])}finally{clearTimeout(timer)}}
try{
 await mkdir(runtime,{recursive:true})
 const manifest=JSON.parse(await readFile(join(binaryRoot,'oncall-verification.json'),'utf8').catch(async()=>await readFile(join(binaryRoot,'../release.json'),'utf8')))
 assert.equal(manifest.version,'3.16.0');assert.equal(manifest.archiveSha256,'89c03c2f24400fb58668440b6d7226f68564acda27d657e77acfbda42be32cb3')
 assert.equal(sha(await readFile(promExe)),manifest.executableSha256);assert.equal(sha(await readFile(promtool)),manifest.promtoolSha256);await access(java)
 await free(19092);await free(18083)
 const config=join(runtime,'prometheus.yml');await writeFile(config,'global:\n  scrape_interval: 1s\n  scrape_timeout: 1s\nscrape_configs:\n  - job_name: oncall-http-real-test\n    sample_limit: 100\n    static_configs:\n      - targets: ["127.0.0.1:18083"]\n')
 const validator=spawn(promtool,['check','config',config],{windowsHide:true,stdio:'pipe'});const[code]=await once(validator,'exit');assert.equal(code,0,'Prometheus config validation')
 start('demo',java,['--add-modules','jdk.httpserver','demo-service/MonitorDemo.java','18083'],{...process.env,DEMO_CONTROL_TOKEN:token})
 start('prometheus',promExe,['--config.file='+config,'--storage.tsdb.path='+join(runtime,'data'),'--web.listen-address=127.0.0.1:19092','--storage.tsdb.retention.time=1h','--storage.tsdb.retention.size=64MB','--query.timeout=5s','--query.max-concurrency=2','--log.level=warn'],{...process.env,GOMEMLIMIT:'128MiB',GOMAXPROCS:'2'})
 await poll(async()=>{try{return(await fetch(demo+'/health',{signal:AbortSignal.timeout(1000)})).ok}catch{return false}},Boolean,'demo readiness')
 await poll(async()=>{try{return await query('up{job="oncall-http-real-test"}')}catch{return[]}},r=>r.length===1&&Number(r[0].value[1])===1,'real scrape');report.realPrometheus=true
 await delay(3000);assert.deepEqual(await query(expressions.HTTP_ERROR_RATIO),[],'No traffic cannot claim healthy');report.noTrafficDoesNotClaimHealthy=true
 traffic=true;trafficTask=(async()=>{while(traffic){await fetch(demo+'/api/orders',{signal:AbortSignal.timeout(2000)});await delay(100)}})();trafficTask.catch(e=>{trafficError=e})
 await delay(4000);report.normal=await metrics();assert.ok(report.normal.HTTP_REQUEST_RATE.value>0);assert.equal(report.normal.HTTP_ERROR_RATIO.value,0)
 await control('fault');faulted=true;assert.equal((await fetch(demo+'/api/orders')).status,503)
 await poll(()=>query(expressions.HTTP_ERROR_RATIO),r=>r.length===1&&Number(r[0].value[1])>0,'fault visibility');report.fault=await metrics();assert.ok(report.fault.HTTP_ERROR_RATIO.value>0)
 await control('recover');faulted=false;assert.equal((await fetch(demo+'/api/orders')).status,200)
 await poll(()=>query(expressions.HTTP_ERROR_RATIO),r=>r.length===1&&Number(r[0].value[1])===0,'complete rate-window recovery',75)
 report.recovered=await metrics();assert.ok(report.recovered.HTTP_REQUEST_RATE.value>0);assert.equal(report.recovered.HTTP_ERROR_RATIO.value,0)
 assert.deepEqual(await query('sum(rate(http_server_requests_seconds_count{application="oncall-demo-service",environment="prod"}[1m]))'),[],'Environment isolation')
 if(trafficError)throw trafficError;report.environmentIsolationVerified=true;report.status='PASS';report.expressions=expressions;report.prometheusExecutableSha256=manifest.executableSha256
}catch(e){failure=e;report.error=String(e.message).replaceAll(token,'[REDACTED]');report.status=report.realPrometheus?'FAIL':'BLOCKED'}
finally{
 traffic=false;if(trafficTask)await trafficTask.catch(()=>{});if(faulted){try{await control('recover')}catch{report.faultResetFailed=true}}
 const errors=[];for(const{name,c}of[...children].reverse()){try{await stop(c)}catch(e){errors.push(name+': '+e.message)}}report.cleanupComplete=errors.length===0;if(errors.length){report.cleanupErrors=errors;report.status='FAIL'}
 for(const[name,log]of logs)await writeFile(join(runtime,name+'.log'),log.replaceAll(token,'[REDACTED]'))
 report.finishedAt=new Date().toISOString();await mkdir(join(root,'docs/verification'),{recursive:true});await writeFile(join(root,'docs/verification/http-monitoring-real-smoke.json'),JSON.stringify(report,null,2)+'\n')
}
console.log('真实 HTTP 监控隔离验收：'+report.status)
if(failure){console.error(report.error);process.exitCode=1}
