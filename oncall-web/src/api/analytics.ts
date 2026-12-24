import { ApiError, createApi } from '@/api/client'

/**
 * 模型用量与成本台账的一行聚合（对应后端 `AnalyticsRepository.Total`）。
 * 金额字段可能为空：`costEstimate` 为 null 表示该行没有已配置单价的估算，
 * `costActual` 为 null 表示供应商没有回执实际费用，不能用估算冒充实际。
 */
export interface CostTotal {
  sessionId: string | null
  model: string
  provider: string
  calls: number
  inputTokenReports: number
  outputTokenReports: number
  inputTokens: number | null
  outputTokens: number | null
  estimateReports: number
  costEstimate: number | null
  estimateCurrency: string | null
  actualReports: number
  costActual: number | null
  actualCurrency: string | null
}

export interface CostQuery {
  groupBy?: 'model' | 'session'
  days?: number
  limit?: number
  sessionId?: string
}

/** 与后端 `CostController` 的 `sessionId` 参数校验正则保持一致。 */
export const COST_SESSION_ID_PATTERN =
  /^[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}$/

function clamp(value: number, min: number, max: number): number {
  if (!Number.isFinite(value)) return min
  return Math.min(max, Math.max(min, Math.trunc(value)))
}

/** 构造 `/analytics/cost` 查询串：分组与天数按后端约束收敛，空会话 ID 不发送。 */
export function buildCostQuery(query: CostQuery = {}): string {
  const params = new URLSearchParams()
  params.set('groupBy', query.groupBy === 'session' ? 'session' : 'model')
  params.set('days', String(clamp(query.days ?? 7, 1, 31)))
  params.set('limit', String(clamp(query.limit ?? 100, 1, 100)))
  const sessionId = query.sessionId?.trim()
  if (sessionId) params.set('sessionId', sessionId)
  return params.toString()
}

export const BUDGET_STATES = ['DISABLED', 'NORMAL', 'WARNING', 'EXCEEDED'] as const

export type BudgetState = (typeof BUDGET_STATES)[number]

/**
 * 诊断成本预算快照（对应后端 `CostBudget.Status`）。
 * `DISABLED` 时金额与百分比均为 null；启用后 `usedLast24Hours`/`usedPercent`/`remaining`
 * 只统计滚动 24 小时内与预算同币种的模型估算成本，不代表供应商实际账单。
 */
export interface BudgetStatus {
  enabled: boolean
  state: BudgetState
  currency: string | null
  dailyCostLimit: number | null
  warnPercent: number
  warnThreshold: number | null
  usedLast24Hours: number | null
  usedPercent: number | null
  remaining: number | null
  pricedReports: number
  unpricedReports: number
  windowHours: number
  windowStart: string
  evaluatedAt: string
}

export const BUDGET_STATE_LABELS: Readonly<Record<BudgetState, string>> = {
  DISABLED: '未启用',
  NORMAL: '正常',
  WARNING: '预警',
  EXCEEDED: '超限',
}

function nullableNumber(value: unknown): boolean {
  return value === null || (typeof value === 'number' && Number.isFinite(value))
}

function validBudget(value: unknown): value is BudgetStatus {
  if (!value || typeof value !== 'object') return false
  const row = value as Record<string, unknown>
  if (
    typeof row.enabled !== 'boolean' ||
    typeof row.state !== 'string' ||
    !(BUDGET_STATES as readonly string[]).includes(row.state) ||
    (row.currency !== null && typeof row.currency !== 'string') ||
    typeof row.warnPercent !== 'number' ||
    !Number.isFinite(row.warnPercent) ||
    typeof row.pricedReports !== 'number' ||
    typeof row.unpricedReports !== 'number' ||
    typeof row.windowHours !== 'number' ||
    typeof row.windowStart !== 'string' ||
    typeof row.evaluatedAt !== 'string'
  )
    return false
  const amounts = [
    row.dailyCostLimit,
    row.warnThreshold,
    row.usedLast24Hours,
    row.usedPercent,
    row.remaining,
  ]
  if (!amounts.every(nullableNumber)) return false
  // 启用时状态必须为 NORMAL/WARNING/EXCEEDED 且金额齐全；未启用时只能为 DISABLED。
  if (row.enabled) return row.state !== 'DISABLED' && amounts.every((amount) => amount !== null)
  return row.state === 'DISABLED'
}

/** 读取诊断成本预算快照；服务端 403（缺少 cost:read）时原样抛出 ApiError。 */
export async function fetchBudgetStatus(
  authorization: string,
  signal?: AbortSignal,
): Promise<BudgetStatus> {
  const value = await createApi(authorization).request<BudgetStatus>('/analytics/budget', {
    signal,
  })
  if (!validBudget(value)) throw new ApiError(200, 'INVALID_RESPONSE', '预算数据格式不正确')
  return value
}

function validRow(value: unknown): boolean {
  if (!value || typeof value !== 'object') return false
  const row = value as Record<string, unknown>
  return typeof row.model === 'string' && typeof row.provider === 'string' && typeof row.calls === 'number'
}

/**
 * 读取模型用量与成本聚合，仅管理员可用（服务端 403 时原样抛出 ApiError）。
 * 返回结构不是数组时按无效响应处理，避免页面拿到半残数据渲染出错。
 */
export async function fetchCostTotals(
  authorization: string,
  query: CostQuery = {},
  signal?: AbortSignal,
): Promise<CostTotal[]> {
  const rows = await createApi(authorization).request<CostTotal[]>(
    '/analytics/cost?' + buildCostQuery(query),
    { signal },
  )
  if (!Array.isArray(rows) || !rows.every(validRow))
    throw new ApiError(200, 'INVALID_RESPONSE', '成本数据格式不正确')
  return rows
}
