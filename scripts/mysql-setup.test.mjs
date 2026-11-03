import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, readFile, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawnSync } from 'node:child_process'
import { assertFreshTarget, preflightSql, createSql, createEnvironment, environmentText } from './lib/mysql-setup.mjs'

const root = fileURLToPath(new URL('..', import.meta.url))
test('preflight only queries metadata and rejects any existing database or account', () => {
  const sql = preflightSql()
  assert.match(sql, /^SELECT /)
  assert.doesNotMatch(sql, /CREATE|DROP|ALTER|GRANT/)
  assert.doesNotThrow(() => assertFreshTarget('__ONCALL_PREFLIGHT__:0:0'))
  for (const line of ['__ONCALL_PREFLIGHT__:1:0', '__ONCALL_PREFLIGHT__:0:1', '__ONCALL_PREFLIGHT__:1:2', 'invalid'])
    assert.throws(() => assertFreshTarget(line))
})
test('account is loopback only and permissions are scoped to one database', () => {
  const sql = createSql('a'.repeat(64))
  assert.match(sql, /CREATE DATABASE oncall CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;/)
  assert.match(sql, /GRANT ALL PRIVILEGES ON oncall\.\* TO 'oncall'@'127\.0\.0\.1';/)
  assert.doesNotMatch(sql, /IF NOT EXISTS|DROP|ALTER USER|GRANT OPTION|ON \*\.\*/)
})
test('unsafe passwords cannot become SQL literals', () => {
  for (const value of ["x'; DROP DATABASE other; --", '', 'a'.repeat(63), 'Z'.repeat(64)]) assert.throws(() => createSql(value))
})
test('generated credentials are independent and environment output is inert', () => {
  const a = createEnvironment(), b = createEnvironment()
  const keys = ['ONCALL_DB_PASSWORD', 'ONCALL_WEBHOOK_SECRET', 'ONCALL_ADMIN_PASSWORD', 'ONCALL_OPERATOR_PASSWORD']
  assert.equal(new Set(keys.map(k => a[k])).size, 4)
  for (const k of keys) { assert.match(a[k], /^[a-f0-9]{48,64}$/); assert.notEqual(a[k], b[k]) }
  assert.match(environmentText(a), /ONCALL_DB_USER=oncall\n/)
  assert.ok(Object.isFrozen(a))
})
test('print-plan performs no connection or writes and prints no generated secrets', () => {
  const run = spawnSync(process.execPath, ['scripts/setup-mysql.mjs', '--print-plan'], { cwd: root, encoding: 'utf8', env: { ...process.env, ONCALL_MYSQL_CLIENT: 'not-a-client' } })
  assert.equal(run.status, 0)
  assert.match(run.stdout, /127.0.0.1:3306/)
  assert.doesNotMatch(run.stdout, /[a-f0-9]{48}/)
})
test('PowerShell env loader parses values without evaluating code and respects process settings', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'oncall-env-test-'))
  const file = join(dir, 'settings.env'), result = join(dir, 'result.json')
  await writeFile(file, 'ONCALL_ENV_TEST_VALUE=from-file\nONCALL_ENV_TEST_LITERAL=$(throw "must not execute")\n')
  const quote = value => "'" + value.replaceAll("'", "''") + "'"
  const script = '. ' + quote(join(root, 'scripts/load-env.ps1')) + ' -Path ' + quote(file) +
    '; @{value=$env:ONCALL_ENV_TEST_VALUE;literal=$env:ONCALL_ENV_TEST_LITERAL} | ConvertTo-Json | Set-Content -Encoding UTF8 -LiteralPath ' + quote(result)
  const run = spawnSync(process.env.ONCALL_POWERSHELL ?? 'pwsh', ['-NoProfile', '-Command', script], { encoding: 'utf8', windowsHide: true,
    env: { ...process.env, ONCALL_ENV_TEST_VALUE: 'process-wins' } })
  assert.equal(run.status, 0, run.stderr)
  assert.equal(run.stderr, '')
  const actual = JSON.parse((await readFile(result, 'utf8')).replace(/^\uFEFF/, ''))
  assert.equal(actual.value, 'process-wins')
  assert.equal(actual.literal, '$(throw "must not execute")')
})
test('invalid env rows are rejected before partially changing process configuration', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'oncall-env-test-'))
  const file = join(dir, 'invalid.env')
  await writeFile(file, 'ONCALL_ENV_TEST_NEW=value\nPATH=untrusted\n')
  const quote = value => "'" + value.replaceAll("'", "''") + "'"
  const script = '$ErrorActionPreference = \'Stop\'; try { . ' + quote(join(root, 'scripts/load-env.ps1')) + ' -Path ' + quote(file) +
    '; exit 3 } catch { if ($null -eq $env:ONCALL_ENV_TEST_NEW) { exit 0 } else { exit 4 } }'
  const run = spawnSync(process.env.ONCALL_POWERSHELL ?? 'pwsh', ['-NoProfile', '-Command', script], { windowsHide: true })
  assert.equal(run.status, 0)
})
