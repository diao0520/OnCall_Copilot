import assert from 'node:assert/strict'
import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { execFile } from 'node:child_process'
import { promisify, parseEnv } from 'node:util'
const execute = promisify(execFile)
const configuration = parseEnv(await readFile('.local/.env', 'utf8'))
const mysql = configuration.ONCALL_MYSQL_CLIENT ?? 'D:/data/phpstudy_pro/Extensions/MySQL8.0.12/bin/mysql.exe'
const url = new URL(configuration.ONCALL_DB_URL.replace(/^jdbc:/, ''))
assert.equal(url.hostname, '127.0.0.1')
assert.equal(url.pathname, '/oncall')
const query = async sql => (await execute(mysql, ['--no-defaults', '--protocol=TCP', '--host=' + url.hostname,
  '--port=' + (url.port || '3306'), '--user=' + configuration.ONCALL_DB_USER, '--database=oncall',
  '--batch', '--raw', '--skip-column-names', '--default-character-set=utf8mb4', '--execute=' + sql],
  { env: { ...process.env, MYSQL_PWD: configuration.ONCALL_DB_PASSWORD }, windowsHide: true, timeout: 30000 })).stdout.trim()
const tables = JSON.parse(await readFile('docs/database/schema-comments.json', 'utf8'))
async function snapshot() {
  const result = {}
  for (const table of Object.keys(tables)) {
    const text = await query('SHOW CREATE TABLE ' + table)
    const ddl = text.slice(text.indexOf('\t') + 1)
    const normalized = ddl.replace(/ COMMENT(?:=| )'(?:[^']|'')*'/g, '')
      .replace(/ CHARACTER SET utf8mb4(?= COLLATE utf8mb4_bin)/g, '')
      .replace(/\) ENGINE=InnoDB AUTO_INCREMENT=\d+ /g, ') ENGINE=InnoDB ')
    result[table] = { normalized, count: Number(await query('SELECT COUNT(*) FROM ' + table)) }
  }
  return result
}
if (process.argv.includes('--before')) {
  await writeFile('.local/schema-comments/before-apply.json', JSON.stringify(await snapshot(), null, 2))
  console.log('已保存16张项目表的迁移前结构与行数快照。')
} else {
  const before = JSON.parse(await readFile('.local/schema-comments/before-apply.json', 'utf8'))
  assert.deepEqual(Object.keys(before).sort(),Object.keys(tables).sort(),'注释快照不包含当前所有表，请先在目标迁移前重新采集--before；历史V6快照不可用于V8新增表的结构比较')
  const after = await snapshot()
  const normalize = text => text.replace(/ COMMENT(?:=| )'(?:[^']|'')*'/g, '').replace(/ CHARACTER SET utf8mb4(?= COLLATE utf8mb4_bin)/g, '').replace(/\) ENGINE=InnoDB AUTO_INCREMENT=\d+ /g, ') ENGINE=InnoDB ')
  for (const table of Object.keys(before)) {
    assert.equal(after[table].normalized, normalize(before[table].normalized), table + '非注释结构发生变化')
    assert.equal(after[table].count, before[table].count, table + '业务行数发生变化')
  }
  let columnCount = 0
  for (const [table, spec] of Object.entries(tables)) {
    assert.equal(await query("SELECT TABLE_COMMENT FROM information_schema.tables WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='" + table + "'"), spec.comment)
    const columns = await query("SELECT COLUMN_NAME,COLUMN_COMMENT FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='" + table + "' ORDER BY ORDINAL_POSITION")
    for (const line of columns.split(/\r?\n/)) {
      const separator = line.indexOf('\t')
      const name = line.slice(0, separator), comment = line.slice(separator + 1)
      assert.equal(comment, spec.columns[name], table + '.' + name)
      columnCount++
    }
  }
  const version = await query("SELECT success FROM flyway_schema_history WHERE version='7'")
  assert.equal(version, '1')
  assert.equal(await query("SELECT success FROM flyway_schema_history WHERE version='6'"), '1')
  const report = { tables: Object.keys(tables).length, columns: columnCount, missingTableComments: 0, missingColumnComments: 0,
    unchangedNonCommentSchema: true, unchangedBusinessRowCounts: true, flywayV6AndV7Success: true }
  await mkdir('docs/verification', { recursive: true })
  await writeFile('docs/verification/database-comments.json', JSON.stringify(report, null, 2) + '\n')
  console.log(JSON.stringify(report))
}
