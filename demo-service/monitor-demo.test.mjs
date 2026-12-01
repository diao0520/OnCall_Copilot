import assert from 'node:assert/strict'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {randomBytes} from 'node:crypto'
import {mkdir,writeFile} from 'node:fs/promises'
const token=randomBytes(32).toString('hex'),port=18082,base='http://127.0.0.1:'+port
await mkdir('.local/demo-service-tests',{recursive:true})
const child=spawn('D:/Java/jdk-21.0.12/bin/java.exe',['--add-modules','jdk.httpserver','demo-service/MonitorDemo.java',String(port)],{windowsHide:true,env:{...process.env,DEMO_CONTROL_TOKEN:token},stdio:['ignore','pipe','pipe']})
let log=''
child.stdout.on('data',b=>{log+=b});child.stderr.on('data',b=>{log+=b})
const pause=ms=>new Promise(resolve=>setTimeout(resolve,ms))
async function response(path,method='GET',body,controlToken=token){
 return fetch(base+path,{method,signal:AbortSignal.timeout(3000),headers:{'X-Demo-Token':controlToken},body})
}
const count=text=>Number(text.match(/jvm_threads_live_threads\{application="oncall-demo-service",environment="dev"\} (\d+)/)?.[1])
let cases=0
try{
 const deadline=Date.now()+30000;let ready=false
 while(Date.now()<deadline){try{if((await response('/health')).ok){ready=true;break}}catch{}if(child.exitCode!==null)throw Error('demo exited: '+log);await pause(200)}
 assert.ok(ready,'demo ready');cases++
 const before=await(await response('/metrics')).text()
 assert.match(before,/jvm_memory_used_bytes\{application="oncall-demo-service",environment="dev",area="heap"\} [1-9]\d*/)
 assert.ok(count(before)>0);cases++
 assert.equal((await response('/api/orders')).status,200);cases++
 assert.equal((await response('/control/fault','POST','{}','wrong')).status,403);cases++
 assert.equal((await response('/control/fault','POST','{"mode":"shell","command":"ignored"}')).status,400);cases++
 assert.equal((await response('/control/fault','POST','{"mode":"thread-pressure","extra":true}')).status,400);cases++
 assert.equal((await response('/metrics?bad=true')).status,400);cases++
 const initialMetrics=await(await response('/metrics')).text()
 assert.match(initialMetrics,/http_server_requests_seconds_count\{[^}]*status="200"\} 1/)
 assert.match(initialMetrics,/http_server_requests_seconds_count\{[^}]*status="503"\} 0/)
 assert.doesNotMatch(initialMetrics,/uri="\/(health|metrics)"/);cases++
 const fault=await response('/control/fault','POST','{"mode":"thread-pressure"}')
 assert.equal(fault.status,200);assert.deepEqual(await fault.json(),{faulted:true,pressureThreadCount:8});cases++
 assert.equal((await response('/api/orders')).status,503);assert.equal((await response('/health')).status,503);cases++
 const failedMetrics=await(await response('/metrics')).text()
 assert.match(failedMetrics,/http_server_requests_seconds_count\{[^}]*status="503"\} 1/)
 assert.match(failedMetrics,/http_server_requests_seconds_bucket\{[^}]*le="\+Inf"\} 1/);cases++
 const after=await(await response('/metrics')).text()
 assert.ok(count(after)>=count(before)+6,'genuine JVM thread increase');cases++
 for(let i=0;i<5;i++)assert.deepEqual(await(await response('/control/fault','POST','{}')).json(),{faulted:true,pressureThreadCount:8});cases++
 assert.equal((await response('/control/recover','POST','{"command":"restart"}')).status,400);cases++
 assert.deepEqual(await(await response('/control/recover','POST','{}')).json(),{faulted:false,pressureThreadCount:0});cases++
 assert.equal((await response('/api/orders')).status,200);assert.equal((await response('/health')).status,200);cases++
 assert.ok(count(await(await response('/metrics')).text())<=count(after)-6,'pressure threads released');cases++
 assert.equal((await response('/control/status','GET',undefined,'wrong')).status,403);cases++
}finally{
 if(child.exitCode===null){const ended=once(child,'exit');child.kill();await ended}
 await writeFile('.local/demo-service-tests/service.log',log.replaceAll(token,'[REDACTED]'),'utf8')
}
assert.ok(child.exitCode!==null||child.signalCode!==null)
await writeFile('.local/demo-service-tests/results.json',JSON.stringify({validatedAt:new Date().toISOString(),cases,realJvmMetrics:true,boundedPressureThreads:8,isolatedPort:port,childCleaned:true},null,2)+'\n')
console.log('演示服务'+cases+'项HTTP与真实JVM边界验证通过，测试子进程已清理。')
