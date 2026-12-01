import { afterEach, expect, it, vi } from 'vitest'
import {
  createRecoveryLoader,
  recoveryResultLabel,
  recoveryErrorMessage,
  usablePass,
  canVerifyOrder,
  latestUsablePass,
  recoveryLocalTime,
} from '@/api/recovery'
import type { RecoveryState } from '@/api/recovery'
afterEach(() => vi.unstubAllGlobals())
const check = {
  checkId: 'c',
  workOrderId: 'w',
  incidentId: 'i',
  ruleId: 'r',
  ruleVersion: 1,
  status: 'COMPLETED',
  result: 'PASS',
  errorCode: null,
  windowStart: '2026-11-07T01:00:00Z',
  windowEnd: '2026-11-07T01:05:00Z',
  createdAt: '2026-11-07T01:05:00Z',
  completedAt: '2026-11-07T01:05:01Z',
  validUntil: '2099-01-01T00:00:00Z',
  observations: [],
  current: true,
}
const response = (data: unknown, status = 200) =>
  new Response(JSON.stringify({ code: 'SCOPE_DENIED', data }), { status })
it('未知与通过明确区分，失效过期PASS不能使用', () => {
  expect(recoveryResultLabel('UNKNOWN')).toBe('无法确认')
  expect(usablePass(check)).toBe(true)
  expect(usablePass({ ...check, current: false })).toBe(false)
  expect(usablePass({ ...check, validUntil: '2000-01-01T00:00:00Z' })).toBe(false)
  expect(usablePass({ ...check, status: 'RUNNING' })).toBe(false)
  expect(recoveryErrorMessage({ code: 'RECOVERY_UNKNOWN' })).toContain('确认')
})
it('读取规则和历史只GET，不触发验证', async () => {
  const fetcher = vi.fn().mockImplementation(() => Promise.resolve(response([])))
  vi.stubGlobal('fetch', fetcher)
  let last: RecoveryState | undefined
  await createRecoveryLoader('Basic x', (s) => {
    last = s
  }).load('w', 'order-service', 'dev')
  expect(last?.error).toBe('')
  expect(fetcher).toHaveBeenCalledTimes(2)
  expect(fetcher.mock.calls.every((c) => (c[1].method ?? 'GET') === 'GET')).toBe(true)
})
it.each([401, 403, 404])('权限%i清空历史且上报', async (status) => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation(() => Promise.resolve(response(null, status))),
  )
  const denied = vi.fn()
  let last: RecoveryState | undefined
  await createRecoveryLoader(
    'Basic x',
    (s) => {
      last = s
    },
    denied,
  ).load('w', 'order-service', 'dev')
  expect(last?.checks).toEqual([])
  expect(last?.rules).toEqual([])
  expect(denied).toHaveBeenCalled()
})
it('切换工单迟到响应不能覆盖', async () => {
  let resolve: (x: Response) => void = () => {}
  const f = vi
    .fn()
    .mockImplementationOnce(
      () =>
        new Promise<Response>((r) => {
          resolve = r
        }),
    )
    .mockImplementation(() => Promise.resolve(response([])))
  vi.stubGlobal('fetch', f)
  let last: RecoveryState | undefined
  const l = createRecoveryLoader('Basic x', (s) => {
    last = s
  })
  const first = l.load('old', 'order-service', 'dev')
  await l.load('new', 'order-service', 'dev')
  resolve(response([]))
  await first
  expect(last?.checks).toEqual([])
})

it('拒绝格式错误数据，不能当作当前PASS', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation(() => Promise.resolve(response({ status: 'PASS' }))),
  )
  let last: RecoveryState | undefined
  await createRecoveryLoader('Basic x', (x) => {
    last = x
  }).load('w', 'order-service', 'dev')
  expect(last?.error).toContain('格式')
  expect(last?.checks).toEqual([])
})
it('卸载后不发布迟到响应', async () => {
  const release: Array<(value: Response) => void> = []
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation(() => new Promise<Response>((r) => release.push(r))),
  )
  const listener = vi.fn(),
    loader = createRecoveryLoader('Basic x', listener),
    pending = loader.load('w', 'order-service', 'dev')
  loader.dispose()
  for (const done of release) done(response([]))
  await pending
  expect(listener).toHaveBeenCalledTimes(1)
})
it('未完成或缺有效期的结论不能用来关闭', () => {
  expect(usablePass({ ...check, result: 'FAIL' })).toBe(false)
  expect(usablePass({ ...check, result: 'UNKNOWN' })).toBe(false)
  expect(usablePass({ ...check, validUntil: null })).toBe(false)
  expect(recoveryErrorMessage({ code: 'RECOVERY_THRESHOLD_FAILED' })).toContain('未通过')
  expect(recoveryErrorMessage({ code: 'RECOVERY_CHECK_EXPIRED' })).toContain('过期')
})

it('恢复后允许只读重验，事件关闭则禁止；最新失败不能沿用旧PASS', () => {
  expect(canVerifyOrder('RESOLVED', 'MITIGATED')).toBe(true)
  expect(canVerifyOrder('CLOSED', 'RESOLVED')).toBe(true)
  expect(canVerifyOrder('CLOSED', 'CLOSED')).toBe(false)
  expect(canVerifyOrder('IN_PROGRESS', 'MITIGATED')).toBe(false)
  expect(latestUsablePass([{ ...check, checkId: 'new', result: 'FAIL' }, check])).toBeUndefined()
  expect(latestUsablePass([check])?.checkId).toBe('c')
})

it('默认恢复时间保留窗口秒数，不截断到分钟', () => {
  const value = '2026-11-07T01:05:30.123Z'
  const local = recoveryLocalTime(value)
  expect(local.endsWith(':30')).toBe(true)
  expect(Date.parse(local)).toBeLessThanOrEqual(Date.parse(value))
  expect(Date.parse(local)).toBeGreaterThan(Date.parse(value) - 1000)
})
