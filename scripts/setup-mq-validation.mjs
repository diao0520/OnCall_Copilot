import { spawn } from 'node:child_process'
import { access, mkdir, open } from 'node:fs/promises'
import { constants } from 'node:fs'
import { createInterface } from 'node:readline'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'
import { assertFreshTarget, preflightSql, createSql, createEnvironment, environmentText } from './lib/mysql-setup.mjs'

const root = fileURLToPath(new URL('..', import.meta.url))
const envPath = join(root, '.local', '.env.mq-validation')
const mysql = process.env.ONCALL_MYSQL_CLIENT ?? 'D:/data/phpstudy_pro/Extensions/MySQL8.0.12/bin/mysql.exe'
const admin = process.env.ONCALL_MYSQL_ADMIN_USER ?? 'root'

if (process.argv.includes('--print-plan')) {
  console.log('目标：127.0.0.1:3306；先拒绝已有oncall库或任意host下同名账号，再创建专用库和账号。')
  console.log("授权范围：oncall_mq_validation.*；账户：'oncall_mq_validation'@'127.0.0.1'；不含全局权限或GRANT OPTION。")
  console.log('管理员密码由mysql客户端在本机交互读取；应用随机凭据仅写入.local/.env.mq-validation。')
  process.exit(0)
}

async function run() {
  if (!process.stdin.isTTY) throw new Error('请在本机交互终端执行，以便mysql安全读取管理员密码')
  if (!/^[A-Za-z0-9_]{1,32}$/.test(admin)) throw new Error('管理员用户名格式不合法')
  await access(mysql, constants.X_OK)
  try {
    await access(envPath)
    throw new Error('.local/.env.mq-validation已存在，已停止；请先检查已有配置，不会覆盖')
  } catch (error) { if (error.code !== 'ENOENT') throw error }

  const childEnvironment = { ...process.env }
  delete childEnvironment.MYSQL_PWD
  console.log('正在连接本机MySQL。请输入mysql提示的管理员密码；密码不会写入命令参数或项目文件。')
  const child = spawn(mysql, ['--no-defaults', '--protocol=TCP', '--host=127.0.0.1', '--port=3306',
    '--user=' + admin, '--password', '--batch', '--raw', '--skip-column-names', '--unbuffered',
    '--default-character-set=utf8mb4', '--connect-timeout=5', '--skip-reconnect'],
    { windowsHide: true, env: childEnvironment, stdio: ['pipe', 'pipe', 'inherit'] })
  const lines = createInterface({ input: child.stdout })
  let waiting
  child.on('error', () => { waiting?.reject(new Error('无法启动mysql客户端')); waiting = undefined })
  child.on('exit', () => { waiting?.reject(new Error('mysql会话已结束；若已创建.env请保留，用于核对部分完成状态')); waiting = undefined })
  child.stdin.on('error', () => { waiting?.reject(new Error('mysql输入通道已关闭')); waiting = undefined })
  lines.on('line', line => { if (waiting && line.startsWith(waiting.marker)) { const current = waiting; waiting = undefined; current.resolve(line) } })
  async function query(sql, marker) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => { waiting = undefined; reject(new Error('数据库操作超时；请检查本机交互和服务状态')) }, 120000)
      waiting = { marker, resolve: value => { clearTimeout(timer); resolve(value) }, reject: error => { clearTimeout(timer); reject(error) } }
      child.stdin.write(sql + '\n')
    })
  }
  let envWritten = false
  try {
    assertFreshTarget(await query(preflightSql().replaceAll("'oncall'", "'oncall_mq_validation'"), '__ONCALL_PREFLIGHT__:'))
    const values = { ...createEnvironment(), ONCALL_DB_URL: 'jdbc:mysql://127.0.0.1:3306/oncall_mq_validation?connectionTimeZone=UTC', ONCALL_DB_USER: 'oncall_mq_validation' }
    await mkdir(join(root, '.local'), { recursive: true })
    // Reserve the file exclusively before DDL so a later failure never loses its account password.
    const handle = await open(envPath, 'wx', 0o600)
    try { await handle.writeFile(environmentText(values), 'utf8'); await handle.sync(); envWritten = true }
    finally { await handle.close() }
    await query(createSql(values.ONCALL_DB_PASSWORD).replaceAll('oncall', 'oncall_mq_validation'), '__ONCALL_SETUP_OK__')
    console.log('创建完成：oncall_mq_validation验证数据库及专用账号；随机数据库和应用凭据已保存到.local/.env.mq-validation，未显示密码。')
    console.log('专项验收：node scripts/mq-reliability.mjs')
  } catch (error) {
    if (envWritten) console.error('MySQL DDL不支持整体回滚；.local/.env已保留，脚本不会自动删除库或账号。请根据mysql报错核对已完成步骤。')
    throw error
  } finally {
    waiting = undefined
    lines.close()
    child.stdin.end()
    if (child.exitCode === null) child.kill()
  }
}
run().catch(error => { console.error(error.message); process.exitCode = 1 })
