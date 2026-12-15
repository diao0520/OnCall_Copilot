import { ApiError, createApi, errorMessage } from '@/api/client'

export interface GraphStep {
  stepId: string
  node: string
  attempt: number
  status: string
  fencingToken: number
  startedAt: string
  completedAt: string | null
  errorCode: string | null
}
export interface GraphDecision {
  tool: string
  decision: string
}
export interface GraphView {
  graphVersion: string
  node: string
  status: string
  fencingToken: number
  toolReservations: number
  modelReservations: number
  stepCount: number
  maxTools: number
  maxModels: number
  maxSteps: number
  deadlineAt: string
  version: number
  steps: GraphStep[]
  decisions?: GraphDecision[]
  stopReason?: string | null
}
export interface GraphState {
  loading: boolean
  graph: GraphView | null
  error: string
}
export interface GraphLoader {
  load(sessionId?: string, signal?: AbortSignal): Promise<void>
  dispose(): void
}
const nodeLabels: Readonly<Record<string, string>> = {
  CHECKPOINT_INIT: '初始化检查点',
  LOAD_INCIDENT: '读取事件快照',
  QUERY_REWRITE: '准备检索条件',
  RETRIEVE_KB: '检索授权知识',
  RUN_TOOLS: '采集只读工具',
  PLAN: '规划只读查询',
  SELECT_TOOL: '选择授权工具',
  SUMMARIZE: '生成结构化报告',
  APPROVAL_GATE: '工单审批',
  FINALIZE: '保存最终结果',
}
const statusLabels: Readonly<Record<string, string>> = {
  READY: '等待执行',
  RUNNING: '执行中',
  WAITING_APPROVAL: '等待人工审批',
  COMPLETED: '已完成',
  PARTIAL: '部分完成',
  FAILED: '执行失败',
  INTERRUPTED: '执行中断',
  CANCELLED: '已取消',
}
export function graphNodeLabel(node: string): string {
  const toolLabels: Readonly<Record<string, string>> = {
    QUERY_METRICS: '指标',
    QUERY_TRACES: 'Trace',
    SEARCH_LOGS: '日志',
    HEALTH_CHECK: '健康',
    GET_DEPLOYMENT: '部署信息',
  }
  for (const [prefix, label] of [
    ['RUN_TOOL_', '查询'],
    ['SELECT_TOOL_', '选择查询：'],
    ['CHECK_EVIDENCE_', '核对证据：'],
  ] as const) {
    if (node.startsWith(prefix)) {
      const tool = toolLabels[node.slice(prefix.length)]
      return tool ? label + tool : '未知节点'
    }
  }
  return nodeLabels[node] ?? '未知节点'
}
export function graphStatusLabel(status: string): string {
  return statusLabels[status] ?? '未知状态'
}
export function graphDecisionLabel(value: string): string {
  return (
    (
      {
        CONTINUE: '继续核对下一项证据',
        STOP_SUFFICIENT_REMOTE: '已取得足够种类的远程观测，结束查询',
        STOP_PLAN_EXHAUSTED: '已完成本次允许的查询，保留证据限制',
        MODEL_STOP_NO_LIVE_EVIDENCE: '本次规划未选择工具，尚无实时观测证据',
      } as Readonly<Record<string, string>>
    )[value] ?? '未知决策'
  )
}
function record(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}
function count(value: unknown): boolean {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
}
function timestamp(value: unknown): value is string {
  return typeof value === 'string' && Number.isFinite(Date.parse(value))
}
function validGraph(value: unknown): value is GraphView {
  if (
    !record(value) ||
    typeof value.graphVersion !== 'string' ||
    typeof value.node !== 'string' ||
    typeof value.status !== 'string' ||
    !timestamp(value.deadlineAt) ||
    !Array.isArray(value.steps)
  )
    return false
  const counters = [
    'fencingToken',
    'toolReservations',
    'modelReservations',
    'stepCount',
    'maxTools',
    'maxModels',
    'maxSteps',
    'version',
  ]
  if (!counters.every((key) => count(value[key])) || value.steps.length > 200) return false
  if (
    value.stopReason !== undefined &&
    value.stopReason !== null &&
    typeof value.stopReason !== 'string'
  )
    return false
  if (
    value.decisions !== undefined &&
    (!Array.isArray(value.decisions) ||
      value.decisions.length > 5 ||
      !value.decisions.every(
        (item: unknown) =>
          record(item) && typeof item.tool === 'string' && typeof item.decision === 'string',
      ))
  )
    return false
  return value.steps.every(
    (step: unknown) =>
      record(step) &&
      typeof step.stepId === 'string' &&
      typeof step.node === 'string' &&
      typeof step.status === 'string' &&
      count(step.attempt) &&
      count(step.fencingToken) &&
      timestamp(step.startedAt) &&
      (step.completedAt === null || timestamp(step.completedAt)) &&
      (step.errorCode === null || typeof step.errorCode === 'string'),
  )
}
export function createGraphLoader(
  authorization: string,
  listener: (state: GraphState) => void,
  onDenied: (cause: ApiError) => void = () => {},
): GraphLoader {
  const api = createApi(authorization)
  let generation = 0
  let request: AbortController | undefined
  let disposed = false
  return {
    async load(sessionId, signal): Promise<void> {
      if (disposed) return
      const current = ++generation
      request?.abort()
      const control = new AbortController()
      request = control
      const requestSignal = signal ? AbortSignal.any([control.signal, signal]) : control.signal
      if (!sessionId || requestSignal.aborted) {
        listener({ loading: false, graph: null, error: '' })
        return
      }
      listener({ loading: true, graph: null, error: '' })
      try {
        const value = await api.request<unknown>(
          '/diagnoses/' + encodeURIComponent(sessionId) + '/steps',
          { signal: requestSignal },
        )
        if (disposed || current !== generation || requestSignal.aborted) return
        if (value !== null && !validGraph(value))
          throw new ApiError(200, 'INVALID_GRAPH_RESPONSE', '诊断编排记录格式不正确')
        listener({ loading: false, graph: value, error: '' })
      } catch (cause) {
        if (disposed || current !== generation || requestSignal.aborted) return
        control.abort()
        listener({ loading: false, graph: null, error: errorMessage(cause) })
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
