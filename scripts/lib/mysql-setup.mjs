import { randomBytes } from 'node:crypto'

export const DATABASE = 'oncall'
export const USER = 'oncall'
export const ACCOUNT_HOST = '127.0.0.1'

export function preflightSql() {
  return "SELECT CONCAT('__ONCALL_PREFLIGHT__:', (SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = 'oncall'), ':', (SELECT COUNT(*) FROM mysql.user WHERE User = 'oncall'));"
}
export function assertFreshTarget(line) {
  const result = /^__ONCALL_PREFLIGHT__:(\d+):(\d+)$/.exec(line)
  if (!result) throw new Error('无法解析数据库预检结果，未执行建库')
  if (Number(result[1]) || Number(result[2])) throw new Error('oncall数据库或账号已存在，已停止；不会覆盖、重置密码或修改授权')
}
export function createSql(password) {
  if (!/^[a-f0-9]{64}$/.test(password)) throw new Error('生成的数据库密码格式不合法')
  return [
    'CREATE DATABASE oncall CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;',
    "CREATE USER 'oncall'@'127.0.0.1' IDENTIFIED BY '" + password + "';",
    "GRANT ALL PRIVILEGES ON oncall.* TO 'oncall'@'127.0.0.1';",
    "SELECT '__ONCALL_SETUP_OK__';",
  ].join('\n')
}
export function createEnvironment() {
  return Object.freeze({
    ONCALL_DB_URL: 'jdbc:mysql://127.0.0.1:3306/oncall?connectionTimeZone=UTC&characterEncoding=UTF-8',
    ONCALL_DB_USER: USER,
    ONCALL_DB_PASSWORD: randomBytes(32).toString('hex'),
    ONCALL_WEBHOOK_SECRET: randomBytes(32).toString('hex'),
    ONCALL_ADMIN_PASSWORD: randomBytes(24).toString('hex'),
    ONCALL_OPERATOR_PASSWORD: randomBytes(24).toString('hex'),
    ONCALL_SCOPE_SERVICES: 'order-service',
    ONCALL_SCOPE_ENVIRONMENTS: 'dev',
  })
}
export function environmentText(values) {
  return '# Local credentials. Do not commit or share this file.\n' +
    Object.entries(values).map(([key, value]) => key + '=' + value).join('\n') + '\n'
}
