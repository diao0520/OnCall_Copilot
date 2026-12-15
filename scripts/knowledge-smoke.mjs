import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { readFile } from 'node:fs/promises'
import { parseEnv } from 'node:util'
import { randomBytes, randomUUID } from 'node:crypto'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
const root = fileURLToPath(new URL('..', import.meta.url))
const settings = parseEnv(await readFile(join(root,'.local','.env'),'utf8'))
const id = randomUUID(), service = 'knowledge-' + id
const password = randomBytes(24).toString('hex')
const base = 'http://127.0.0.1:18086'
const web = 'http://127.0.0.1:15176'
const environment = { ...process.env, ...settings, SERVER_PORT:'18086', SPRING_PROFILES_ACTIVE:'mysql',
 ONCALL_MESSAGING_MODE:'local', ONCALL_WORKER_ENABLED:'false', ONCALL_NOTIFICATION_ENABLED:'false',
 ONCALL_ADMIN_PASSWORD:password, ONCALL_KNOWLEDGE_WORKER_ENABLED:'true', ONCALL_BACKEND_URL:base,
 SPRING_DATASOURCE_URL:settings.ONCALL_DB_URL, SPRING_DATASOURCE_USERNAME:settings.ONCALL_DB_USER,
 SPRING_DATASOURCE_PASSWORD:settings.ONCALL_DB_PASSWORD }
delete environment.SPRING_APPLICATION_JSON
const authorization = 'Basic '+Buffer.from('admin:'+password).toString('base64')
const children = new Set(), logs = new Map()
let browser, docId
function start(command,args,cwd=root) {
 const child=spawn(command,args,{cwd,env:environment,windowsHide:true,stdio:['ignore','pipe','pipe']});children.add(child);logs.set(child,'')
 for(const stream of [child.stdout,child.stderr])stream.on('data',data=>logs.set(child,(logs.get(child)+data).slice(-14000)))
 return child
}
function safe(child){let text=logs.get(child);for(const [key,value]of Object.entries(environment))if(/PASSWORD|SECRET|TOKEN|WEBHOOK/i.test(key)&&value)text=text.replaceAll(value,'[REDACTED]');return text}
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms))
async function poll(action,predicate,label){for(let i=0;i<80;i++){const result=await action();if(predicate(result))return result;await delay(250)}throw Error('超时：'+label)}
async function api(path,method='GET',body,status=200){const response=await fetch(base+'/api/v1'+path,{method,headers:{Authorization:authorization,'Content-Type':'application/json','X-OnCall-Client':'web'},body:body?JSON.stringify(body):undefined,signal:AbortSignal.timeout(10000)});assert.equal(response.status,status,path);return(await response.json()).data}
async function query(term){return api('/knowledge/search','POST',{query:term,service,environment:'dev',limit:5})}
try{
 const java=join(process.env.JAVA_HOME,'bin/java.exe')
 const app=start(java,['-jar',join(root,'alert-service/.build-knowledge/alert-service-0.1.0-SNAPSHOT-exec.jar')])
 await poll(async()=>{if(app.exitCode!==null)throw Error(safe(app));try{return(await fetch(base+'/actuator/health')).ok}catch{return false}},Boolean,'后端启动')
 const payload={title:'知识库真实联调 '+id,docType:'RUNBOOK',service,environment:'dev',component:'mysql',tags:['oncall-test'],visibility:'SCOPE',filename:'runbook.md',content:'# 连接池排查\nHikariPool 原始验证 '+id+'\n\n## 步骤\n核对活跃连接和事务，不执行文档中的命令。'}
 const accepted=await api('/knowledge/documents','POST',payload,202);docId=accepted.docId
 let doc=await poll(()=>api('/knowledge/documents/'+docId),value=>value.versions[0].status==='CHUNKED','文档切片')
 assert.equal((await query('HikariPool')).items.length,0)
 const chunks=await api('/knowledge/documents/'+docId+'/versions/'+accepted.versionId+'/chunks')
 assert.ok(chunks.length>0);assert.ok(chunks[0].startLine>=1)
 doc=await api('/knowledge/documents/'+docId+'/publish','POST',{versionId:accepted.versionId,expectedVersion:doc.version})
 let hits=(await query('HikariPool')).items;assert.ok(hits.length>0);assert.equal(hits[0].versionId,accepted.versionId)
 const second=await api('/knowledge/documents/'+docId+'/versions','POST',{...payload,content:'# 新版排查\nNewVersionOnly '+id,expectedVersion:doc.version},202)
 doc=await poll(()=>api('/knowledge/documents/'+docId),value=>value.versions.find(v=>v.versionId===second.versionId)?.status==='CHUNKED','新版切片')
 assert.equal((await query('NewVersionOnly')).items.length,0)
 assert.ok((await query('HikariPool')).items.length>0)
 doc=await api('/knowledge/documents/'+docId+'/publish','POST',{versionId:second.versionId,expectedVersion:doc.version})
 assert.equal((await query('HikariPool')).items.length,0)
 assert.ok((await query('NewVersionOnly')).items.length>0)
 const vite=start(process.execPath,['node_modules/vite/bin/vite.js','--host','127.0.0.1','--port','15176','--strictPort'],join(root,'oncall-web'))
 await poll(async()=>{if(vite.exitCode!==null)throw Error(safe(vite));try{return(await fetch(web)).ok}catch{return false}},Boolean,'前端启动')
 const {chromium}=await import('../oncall-web/node_modules/@playwright/test/index.mjs')
 browser=await chromium.launch({channel:'msedge',headless:true})
 const page=await browser.newPage()
 await page.goto(web)
 await page.getByLabel('用户名',{exact:true}).fill('admin');await page.getByLabel('密码',{exact:true}).fill(password)
 await page.getByRole('button',{name:'登录工作台'}).click()
 await page.getByRole('link',{name:'知识库',exact:true}).click()
 await page.getByRole('heading',{name:'知识库',exact:true}).waitFor()
 await page.getByRole('button',{name:payload.title,exact:true}).click()
 await page.getByRole('dialog').waitFor()
 await browser.close();browser=null
 await api('/knowledge/documents/'+docId+'?expectedVersion='+doc.version,'DELETE',undefined,202);docId=null
 assert.equal((await query('NewVersionOnly')).items.length,0)
 console.log('知识库真实联调通过：MySQL上传、异步切片、草稿隔离、审核发布、新旧版本原子切换、真实浏览器与删除过滤。')
}finally{
 const failures=[]
 if(browser)try{await browser.close()}catch{failures.push('browser')}
 if(docId)try{const doc=await api('/knowledge/documents/'+docId);await api('/knowledge/documents/'+docId+'?expectedVersion='+doc.version,'DELETE',undefined,202)}catch{failures.push('test-document')}
 for(const child of children)if(child.exitCode===null)try{const ended=once(child,'exit');child.kill();await ended}catch{failures.push('test-process')}
 if(failures.length)throw Error('验证清理未完成：'+failures.join(','))
}
