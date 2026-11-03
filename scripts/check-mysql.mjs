import { createConnection } from 'node:net'
const target = new URL((process.env.ONCALL_DB_URL ?? 'jdbc:mysql://127.0.0.1:3306/oncall').replace(/^jdbc:/, ''))
const host = target.hostname, port = Number(target.port || 3306)
const socket = createConnection({ host, port })
let buffer = Buffer.alloc(0)
socket.setTimeout(3000)
socket.on('data', data => {
  buffer = Buffer.concat([buffer, data])
  if (buffer.length < 5) return
  const packetLength = buffer.readUIntLE(0, 3)
  if (packetLength > 65536 || buffer[4] !== 10) { socket.destroy(new Error('目标端口未返回有效MySQL握手')); return }
  if (buffer.length < packetLength + 4) return
  const end = buffer.indexOf(0, 5)
  if (end < 0) { socket.destroy(new Error('MySQL版本字段无效')); return }
  console.log('MySQL服务可达：' + host + ':' + port + '，版本 ' + buffer.toString('utf8', 5, end) + '；尚未验证账号登录或迁移。')
  socket.end()
})
socket.on('timeout', () => socket.destroy(new Error('MySQL连接超时')))
socket.on('error', error => { console.error('MySQL连接检查失败：' + error.message); process.exitCode = 1 })
