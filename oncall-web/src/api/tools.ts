import { ApiError, createApi, errorMessage } from '@/api/client'

export interface ServiceTarget {
  id: string
  service: string
  environment: string
  displayName: string
  enabled: boolean
  provider: 'SELF' | 'HTTP'
  metricsUrl: string | null
  tracesUrl: string | null
  logsUrl: string | null
  healthUrl: string | null
  externalServiceName: string | null
  logLabel: string | null
  version: number
}
export type TargetRequest = Omit<ServiceTarget, 'id' | 'version'> & {
  expectedVersion: number | null
}
export interface ToolObservation {
  name: string
  value: string
  unit: string | null
  observedAt: string | null
  traceId: string | null
}
export interface ToolCall {
  toolCallId: string
  sessionId: string
  incidentId: string
  requestedBy: string
  targetId: string | null
  targetVersion: number | null
  service: string
  environment: string
  tool: string
  status: string
  errorCode: string | null
  sourceType: string | null
  origin: string | null
  summary: string | null
  queryStartAt: string | null
  queryEndAt: string | null
  startedAt: string
  completedAt: string | null
  durationMs: number | null
  observations: ToolObservation[]
  current: boolean
}
export interface ToolEvidence {
  evidenceId: string
  toolCallId: string
  sessionId: string
  incidentId: string
  targetId: string | null
  targetVersion: number
  service: string
  environment: string
  sourceType: string
  origin: string
  status: string
  summary: string | null
  observedAt: string | null
  queryStartAt: string | null
  queryEndAt: string | null
  resultHash: string | null
  observations: ToolObservation[]
  current: boolean
  sensitivity: 'INTERNAL' | 'RESTRICTED'
  expiryAt: string | null
}
export interface ReportToolSource {
  evidenceId: string
  toolCallId: string
  sourceType: string
  origin: string
  summary: string | null
  queryStartAt: string | null
  queryEndAt: string | null
  observedAt: string | null
}
export interface ToolEvidenceState {
  loading: boolean
  calls: ToolCall[]
  evidence: ToolEvidence[]
  error: string
}
const statusLabels: Readonly<Record<string, string>> = {
  RUNNING: '执行中',
  SUCCESS: '读取成功',
  PARTIAL: '部分数据',
  TIMEOUT: '请求超时',
  FAILED: '读取失败',
  DENIED: '权限拒绝',
  NOT_CONFIGURED: '未配置',
  CANCELLED: '已取消',
}
const originLabels: Readonly<Record<string, string>> = {
  REAL_LOCAL: '真实本地数据',
  REAL_REMOTE: '真实远程数据',
  CONFIGURATION: '配置证据',
  MOCK: '模拟数据',
}
const names: Readonly<Record<string, string>> = {
  query_metrics: '查询服务指标',
  query_traces: '查询链路追踪',
  search_logs: '查询服务日志',
  health_check: '读取服务健康',
  get_deployment: '读取部署配置',
  query_logs: '查询服务日志',
  get_service_health: '读取服务健康',
  get_service_metadata: '读取服务配置',
  search_knowledge: '检索知识',
  get_service_metrics: '读取服务指标',
  get_recent_traces: '读取近期链路',
  get_recent_logs: '读取近期日志',
  get_service_config: '读取服务配置',
  get_incident_context: '读取事件上下文',
}
const observations: Readonly<Record<string, string>> = {
  jvm_heap_used_bytes: 'JVM 堆内存已用',
  jvm_heap_max_bytes: 'JVM 堆内存上限',
  process_cpu_usage: '进程 CPU 使用率',
  process_uptime_seconds: '进程运行时长',
  active_connections: '活跃连接数',
  waiting_threads: '等待线程数',
  health_status: '健康状态',
  available_processors: '可用处理器数',
}
export function toolStatusLabel(status: string): string {
  return statusLabels[status] ?? '未知状态'
}
export function toolStatusTone(
  status: string,
): 'success' | 'warning' | 'running' | 'danger' | 'neutral' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'RUNNING') return 'running'
  if (status === 'PARTIAL' || status === 'NOT_CONFIGURED') return 'warning'
  if (status === 'TIMEOUT' || status === 'FAILED' || status === 'DENIED') return 'danger'
  return 'neutral'
}
export function toolOriginLabel(origin: string | null): string {
  return origin ? (originLabels[origin] ?? '来源待确认') : '尚无数据来源'
}
export function toolNameLabel(name: string): string {
  return names[name] ?? name
}
export function toolObservationLabel(name: string): string {
  return observations[name] ?? name
}
export function createToolEvidenceLoader(
  authorization: string,
  listener: (state: ToolEvidenceState) => void,
  onDenied: (cause: ApiError) => void = () => {},
) {
  const api = createApi(authorization)
  let generation = 0
  let request: AbortController | undefined
  let disposed = false
  return {
    async load(sessionId: string, signal?: AbortSignal): Promise<void> {
      if (disposed) return
      const current = ++generation
      request?.abort()
      const control = new AbortController()
      request = control
      const requestSignal = signal ? AbortSignal.any([control.signal, signal]) : control.signal
      listener({ loading: true, calls: [], evidence: [], error: '' })
      try {
        const path = '/diagnoses/' + encodeURIComponent(sessionId)
        const [calls, evidence] = await Promise.all([
          api.request<ToolCall[]>(path + '/tool-calls', { signal: requestSignal }),
          api.request<ToolEvidence[]>(path + '/evidence', { signal: requestSignal }),
        ])
        if (disposed || current !== generation || requestSignal.aborted) return
        if (!Array.isArray(calls) || !Array.isArray(evidence))
          throw new ApiError(200, 'INVALID_TOOL_RESPONSE', '工具证据格式不正确')
        listener({ loading: false, calls, evidence, error: '' })
      } catch (cause) {
        if (disposed || current !== generation || requestSignal.aborted) return
        control.abort()
        listener({ loading: false, calls: [], evidence: [], error: errorMessage(cause) })
        if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) onDenied(cause)
      }
    },
    dispose(): void {
      disposed = true
      generation++
      request?.abort()
    },
  }
}
