import { ApiError, createApi, errorMessage } from '@/api/client'
export interface RecoveryRule {
  ruleId: string
  version: number
  name: string
  service: string
  environment: string
  selector: string
  unit: string
  comparator: string
  threshold: number
  windowSeconds: number
  sampleIntervalSeconds: number
  minCoverage: number
  maxSampleAgeSeconds: number
  validSeconds: number
  enabled: boolean
  updatedAt: string
}
export interface RecoveryObservation {
  name: string
  value: number
  unit: string
  observedAt: string
  origin: string
  evidenceId: string
}
export interface RecoveryCheck {
  checkId: string
  workOrderId: string
  incidentId: string
  ruleId: string
  ruleVersion: number
  status: string
  result: string | null
  errorCode: string | null
  windowStart: string
  windowEnd: string
  createdAt: string
  completedAt: string | null
  validUntil: string | null
  observations: RecoveryObservation[]
  current: boolean
}
export interface RecoveryState {
  loading: boolean
  rules: RecoveryRule[]
  checks: RecoveryCheck[]
  error: string
}
export function recoveryResultLabel(value: string | null) {
  return (
    ({ PASS: '连续窗口通过', FAIL: '验证未通过', UNKNOWN: '无法确认' } as Record<string, string>)[
      value ?? ''
    ] ?? '尚未判定'
  )
}
export function recoveryStatusLabel(value: string) {
  return (
    (
      {
        QUEUED: '排队中',
        RUNNING: '验证中',
        COMPLETED: '已完成',
        FAILED: '执行失败',
        CANCELLED: '已取消',
      } as Record<string, string>
    )[value] ?? '未知状态'
  )
}
export function recoveryErrorMessage(value: unknown): string {
  const code = value && typeof value === 'object' && 'code' in value ? String(value.code) : ''
  return (
    (
      {
        RECOVERY_UNKNOWN: '观测不足，无法确认恢复；请补齐监控后重新验证。',
        RECOVERY_SOURCE_UNAVAILABLE: '当前监控来源不可用或不代表真实连续窗口，无法确认恢复。',
        RECOVERY_SAMPLES_STALE: '样本已陈旧，无法确认当前恢复状态。',
        RECOVERY_SAMPLES_INCOMPLETE: '样本缺失、单位不符或连续窗口不完整，无法确认恢复。',
        RECOVERY_THRESHOLD_FAILED: '连续窗口出现不满足阈值的观测，恢复验证未通过。',
        RECOVERY_WINDOW_PASSED: '连续窗口符合规则；关闭前仍需复核当前上下文。',
        RECOVERY_FAILED: '连续窗口存在不满足阈值的观测，暂不能标记恢复。',
        RECOVERY_NOT_CURRENT: '验证已失效，请重新验证。',
        RECOVERY_EXPIRED: '验证已过期，请重新验证。',
        RECOVERY_CHECK_EXPIRED: '验证已过期，请重新验证。',
        RECOVERY_PENDING_ALERTS: '仍有尚未处理的关键告警，请先核对告警。',
        RECOVERY_ACTIVE_WORK_ORDERS: '仍有未完成工单，不能关闭事件。',
        RECOVERY_CLOSE_DETAILS_REQUIRED: '请填写处置总结、客户影响及真实恢复时间。',
        RECOVERY_CHECK_MISMATCH: '验证与当前工单或事件不匹配，请重新选择。',
        VERIFICATION_REQUIRED: '需要有效且当前的连续窗口PASS，才能恢复或关闭。',
        RECOVERY_CHECK_REQUIRED: '请先完成恢复验证。',
        RECOVERY_RULE_VERSION_CONFLICT: '规则已变更，请刷新并重新确认。',
        RECOVERY_CONTEXT_CHANGED: '告警、处置或目标已变更，请重新验证。',
        RECOVERY_ACTIVE_ALERTS: '仍有关键告警处于FIRING，不能关闭。',
        ACTIVE_WORK_ORDERS: '仍有未完成工单，不能关闭事件。',
        WORK_ORDER_VERSION_CONFLICT: '工单已变化，请刷新后重试。',
        INCIDENT_VERSION_CONFLICT: '事件已变化，请刷新后重试。',
        IDEMPOTENCY_CONFLICT: '同一请求内容已变化，请重新确认后提交。',
      } as Record<string, string>
    )[code] ?? errorMessage(value)
  )
}
export function usablePass(check: RecoveryCheck, now = Date.now()) {
  return (
    check.status === 'COMPLETED' &&
    check.result === 'PASS' &&
    check.current &&
    check.validUntil !== null &&
    Date.parse(check.validUntil) > now
  )
}
function record(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}
function rules(value: unknown): value is RecoveryRule[] {
  return (
    Array.isArray(value) &&
    value.length <= 100 &&
    value.every(
      (x) =>
        record(x) &&
        typeof x.ruleId === 'string' &&
        typeof x.name === 'string' &&
        typeof x.version === 'number' &&
        typeof x.enabled === 'boolean',
    )
  )
}
function checks(value: unknown): value is RecoveryCheck[] {
  return (
    Array.isArray(value) &&
    value.length <= 100 &&
    value.every(
      (x) =>
        record(x) &&
        typeof x.checkId === 'string' &&
        typeof x.status === 'string' &&
        typeof x.current === 'boolean' &&
        Array.isArray(x.observations),
    )
  )
}
export function createRecoveryLoader(
  authorization: string,
  listener: (s: RecoveryState) => void,
  onDenied: (e: ApiError) => void = () => {},
) {
  const api = createApi(authorization)
  let generation = 0,
    control: AbortController | undefined,
    disposed = false
  return {
    async load(workOrderId: string, service: string, environment: string, signal?: AbortSignal) {
      if (disposed) return
      const current = ++generation
      control?.abort()
      control = new AbortController()
      const actual = signal ? AbortSignal.any([signal, control.signal]) : control.signal
      listener({ loading: true, rules: [], checks: [], error: '' })
      try {
        const [r, c] = await Promise.all([
          api.request<unknown>('/recovery-rules?' + new URLSearchParams({ service, environment }), {
            signal: actual,
          }),
          api.request<unknown>(
            '/work-orders/' + encodeURIComponent(workOrderId) + '/recovery-checks',
            { signal: actual },
          ),
        ])
        if (disposed || actual.aborted || current !== generation) return
        if (!rules(r) || !checks(c))
          throw new ApiError(200, 'INVALID_RECOVERY_RESPONSE', '恢复验证数据格式不正确')
        listener({ loading: false, rules: r, checks: c, error: '' })
      } catch (e) {
        if (disposed || actual.aborted || current !== generation) return
        control.abort()
        listener({ loading: false, rules: [], checks: [], error: recoveryErrorMessage(e) })
        if (e instanceof ApiError && [401, 403, 404].includes(e.status)) onDenied(e)
      }
    },
    dispose() {
      disposed = true
      generation++
      control?.abort()
    },
  }
}

export function canVerifyOrder(orderStatus: string, incidentStatus: string) {
  return (
    incidentStatus !== 'CLOSED' && ['WAITING_VERIFY', 'RESOLVED', 'CLOSED'].includes(orderStatus)
  )
}
export function latestUsablePass(checks: RecoveryCheck[], now = Date.now()) {
  const latest = checks[0]
  return latest && usablePass(latest, now) ? latest : undefined
}

export function recoveryLocalTime(instant: string) {
  const d = new Date(instant)
  return new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 19)
}
