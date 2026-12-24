import { afterEach, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/client'
import { buildCostQuery, fetchBudgetStatus, fetchCostTotals } from '@/api/analytics'
import type { BudgetStatus, CostTotal } from '@/api/analytics'

afterEach(() => vi.unstubAllGlobals())

const row: CostTotal = {
  sessionId: null,
  model: 'priced-model',
  provider: 'EXTERNAL',
  calls: 2,
  inputTokenReports: 1,
  outputTokenReports: 1,
  inputTokens: 100000,
  outputTokens: 200000,
  estimateReports: 1,
  costEstimate: 1.25,
  estimateCurrency: 'USD',
  actualReports: 1,
  costActual: 2.75,
  actualCurrency: 'EUR',
}

function respond(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status })
}

it('查询串按后端约束收敛天数与条数，且空会话 ID 不发送', () => {
  expect(buildCostQuery()).toBe('groupBy=model&days=7&limit=100')
  expect(buildCostQuery({ groupBy: 'session', days: 0, limit: 500, sessionId: '  ' })).toBe(
    'groupBy=session&days=1&limit=100',
  )
  expect(buildCostQuery({ days: 99, limit: 0, sessionId: 'abc' })).toBe(
    'groupBy=model&days=31&limit=1&sessionId=abc',
  )
  // 非数字输入收敛到下限，避免 NaN 混进查询串
  expect(buildCostQuery({ days: Number.NaN, limit: Number.NaN })).toBe(
    'groupBy=model&days=1&limit=1',
  )
})

it('读取成本聚合走 /analytics/cost 并带 Bearer 令牌', async () => {
  const fetcher = vi.fn().mockResolvedValue(respond({ data: [row] }))
  vi.stubGlobal('fetch', fetcher)
  expect(await fetchCostTotals('Bearer token', { groupBy: 'session', days: 14 })).toEqual([row])
  expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/analytics/cost?groupBy=session&days=14&limit=100')
  expect(new Headers(fetcher.mock.calls[0]?.[1].headers).get('Authorization')).toBe('Bearer token')
})

it('返回结构不是数组或行缺字段时按无效响应处理', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(respond({ data: { rows: [] } })))
  await expect(fetchCostTotals('Bearer token')).rejects.toMatchObject({
    code: 'INVALID_RESPONSE',
    message: '成本数据格式不正确',
  })
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(respond({ data: [{ model: 'm' }] })))
  await expect(fetchCostTotals('Bearer token')).rejects.toBeInstanceOf(ApiError)
})

it('服务端拒绝时抛出带状态码的 ApiError，不静默吞掉权限失败', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(respond({ code: 'FORBIDDEN', message: '仅管理员可查看模型成本' }, 403)),
  )
  await expect(fetchCostTotals('Bearer token')).rejects.toMatchObject({
    status: 403,
    code: 'FORBIDDEN',
    message: '仅管理员可查看模型成本',
  })
})

const disabledBudget: BudgetStatus = {
  enabled: false,
  state: 'DISABLED',
  currency: 'USD',
  dailyCostLimit: null,
  warnPercent: 80,
  warnThreshold: null,
  usedLast24Hours: null,
  usedPercent: null,
  remaining: null,
  pricedReports: 0,
  unpricedReports: 0,
  windowHours: 24,
  windowStart: '2026-12-22T12:00:00Z',
  evaluatedAt: '2026-12-22T12:00:00Z',
}

const warningBudget: BudgetStatus = {
  ...disabledBudget,
  enabled: true,
  state: 'WARNING',
  dailyCostLimit: 10,
  warnThreshold: 8,
  usedLast24Hours: 8,
  usedPercent: 80,
  remaining: 2,
  pricedReports: 1,
  unpricedReports: 1,
}

it('读取诊断成本预算快照走 /analytics/budget 并带 Bearer 令牌', async () => {
  const fetcher = vi
    .fn()
    .mockResolvedValueOnce(respond({ data: disabledBudget }))
    .mockResolvedValueOnce(respond({ data: warningBudget }))
  vi.stubGlobal('fetch', fetcher)
  expect(await fetchBudgetStatus('Bearer token')).toEqual(disabledBudget)
  expect(await fetchBudgetStatus('Bearer token')).toEqual(warningBudget)
  expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/analytics/budget')
  expect(new Headers(fetcher.mock.calls[0]?.[1].headers).get('Authorization')).toBe('Bearer token')
})

it('预算结构自相矛盾或字段缺失时按无效响应处理', async () => {
  const invalid: unknown[] = [
    { rows: [] },
    { ...warningBudget, state: 'UNKNOWN' },
    { ...warningBudget, state: 'DISABLED' },
    { ...warningBudget, usedLast24Hours: null },
    { ...disabledBudget, state: 'NORMAL' },
    { ...warningBudget, usedPercent: Number.NaN },
    { ...disabledBudget, evaluatedAt: undefined },
  ]
  for (const data of invalid) {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(respond({ data })))
    await expect(fetchBudgetStatus('Bearer token')).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
      message: '预算数据格式不正确',
    })
  }
})

it('缺少 cost:read 时预算接口的 403 原样抛出', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(respond({ code: 'ACTION_PERMISSION_DENIED', message: '无权限' }, 403)),
  )
  await expect(fetchBudgetStatus('Bearer token')).rejects.toMatchObject({
    status: 403,
    code: 'ACTION_PERMISSION_DENIED',
  })
})
