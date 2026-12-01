import { ApiError, createApi, errorMessage } from '@/api/client'
export interface TicketPayload {
  title: string
  solutionProposal: string
  assigneeId: string
}
export interface TicketCapabilities {
  canRequest: boolean
  canApprove: boolean
  canExecute: boolean
  canAssign: boolean
  services: string[]
  environments: string[]
  assignees: string[]
}
export interface Approval {
  approvalId: string
  incidentId: string
  sessionId: string | null
  status: string
  executionStatus: string
  version: number
  approvedVersion: number | null
  requestedBy: string
  approverId: string | null
  reason: string | null
  riskLevel: string
  purpose: string
  incidentVersion: number
  originalPayload: TicketPayload
  approvedPayload: TicketPayload | null
  payloadHash: string
  approvedPayloadHash: string | null
  createdAt: string
  expiresAt: string
  decidedAt: string | null
  workOrderId: string | null
  errorCode: string | null
}
export interface WorkOrder {
  workOrderId: string
  incidentId: string
  approvalId: string
  orderNo: string
  title: string
  severity: string
  service: string
  environment: string
  purpose: string
  assigneeId: string
  solutionProposal: string
  status: string
  version: number
  actualActions: string | null
  actionResult: string | null
  evidence: string | null
  performedAt: string | null
  createdBy: string
  createdAt: string
  updatedAt: string
  allowedActions: string[]
}
export interface WorkOrderHistory {
  historyId: string
  action: string
  fromStatus: string | null
  toStatus: string
  actorId: string
  reason: string
  occurredAt: string
}
export interface TicketState {
  loading: boolean
  capabilities: TicketCapabilities | null
  username: string
  approvals: Approval[]
  orders: WorkOrder[]
  error: string
}
export interface TicketCommand<T> {
  send(signal?: AbortSignal): Promise<T>
}
export function createTicketCommand<T>(
  authorization: string,
  path: string,
  payload: unknown,
): TicketCommand<T> {
  const api = createApi(authorization),
    key = crypto.randomUUID(),
    body = JSON.stringify(payload)
  return {
    send(signal) {
      return api.request<T>(path, {
        method: 'POST',
        headers: { 'Idempotency-Key': key },
        body,
        signal,
      })
    },
  }
}
export function ticketStatusLabel(value: string): string {
  return (
    (
      {
        PENDING: '待审批',
        APPROVED: '已批准',
        REJECTED: '已驳回',
        CANCELLED: '已取消',
        EXPIRED: '已过期',
        NOT_STARTED: '未创建工单',
        EXECUTING: '正在创建工单',
        SUCCEEDED: '工单已创建',
        FAILED: '执行失败',
        CREATED: '待分派',
        ASSIGNED: '已分派',
        IN_PROGRESS: '处理中',
        WAITING_VERIFY: '等待恢复验证',
        RESOLVED: '已恢复',
        CLOSED: '已关闭',
      } as Record<string, string>
    )[value] ?? '未知状态'
  )
}
export function ticketActionLabel(value: string): string {
  return (
    (
      {
        MANUAL_OVERRIDE: '人工例外关闭',
        ASSIGN: '分派责任人',
        START: '开始处理',
        SUBMIT_FOR_VERIFICATION: '提交恢复验证',
        RETURN_TO_PROGRESS: '退回处理中',
        REASSIGN: '重新分派',
      } as Record<string, string>
    )[value] ?? '执行动作'
  )
}
export function ticketErrorMessage(value: unknown): string {
  const code = value && typeof value === 'object' && 'code' in value ? String(value.code) : ''
  return (
    (
      {
        SELF_APPROVAL_FORBIDDEN: '本人提交的申请需由另一位具权人员审批。',
        APPROVAL_SELF_DECISION_DENIED: '本人提交的申请需由另一位具权人员审批。',
        APPROVAL_EXPIRED: '审批已过期，请重新提交申请。',
        APPROVAL_NOT_EXECUTABLE: '当前审批不可执行，请刷新状态。',
        VERIFICATION_REQUIRED: '尚无有效恢复验证，不能标记恢复或关闭。',
        INCIDENT_VERSION_CONFLICT: '事件已变化，请刷新后重新确认申请。',
        WORK_ORDER_VERSION_CONFLICT: '工单已被更新，请刷新详情后重新确认。',
        APPROVAL_VERSION_CONFLICT: '审批记录已变化，请刷新后重新确认。',
        EVIDENCE_REVOKED: '本次诊断证据已撤回或不再可访问，请重新诊断并申请审批。',
        APPROVAL_EVIDENCE_REVOKED: '诊断证据已失效，不能继续执行此审批。',
        VERSION_CONFLICT: '记录已变化，请刷新后重试。',
        IDEMPOTENCY_CONFLICT: '本次请求内容与先前提交不同，请重新确认后提交。',
      } as Record<string, string>
    )[code] ?? errorMessage(value)
  )
}
function empty(error = ''): TicketState {
  return { loading: false, capabilities: null, username: '', approvals: [], orders: [], error }
}
function object(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}
function capabilities(value: unknown): value is TicketCapabilities {
  return (
    object(value) &&
    ['canRequest', 'canApprove', 'canExecute', 'canAssign'].every(
      (k) => typeof value[k] === 'boolean',
    ) &&
    ['services', 'environments', 'assignees'].every(
      (k) => Array.isArray(value[k]) && (value[k] as unknown[]).every((x) => typeof x === 'string'),
    )
  )
}
function approvals(value: unknown): value is Approval[] {
  return (
    Array.isArray(value) &&
    value.every(
      (item) =>
        object(item) &&
        typeof item.approvalId === 'string' &&
        typeof item.requestedBy === 'string' &&
        typeof item.status === 'string' &&
        typeof item.version === 'number' &&
        object(item.originalPayload) &&
        typeof item.originalPayload.title === 'string' &&
        typeof item.expiresAt === 'string',
    )
  )
}
function orders(value: unknown): value is WorkOrder[] {
  return (
    Array.isArray(value) &&
    value.every(
      (item) =>
        object(item) &&
        typeof item.workOrderId === 'string' &&
        typeof item.status === 'string' &&
        typeof item.version === 'number' &&
        typeof item.title === 'string' &&
        Array.isArray(item.allowedActions),
    )
  )
}
export function createTicketLoader(
  authorization: string,
  listener: (state: TicketState) => void,
  onDenied: (cause: ApiError) => void = () => {},
) {
  const api = createApi(authorization)
  let request: AbortController | undefined,
    generation = 0,
    disposed = false
  return {
    async load(incidentId: string, signal?: AbortSignal): Promise<void> {
      if (disposed) return
      const current = ++generation
      request?.abort()
      request = new AbortController()
      const actualSignal = signal ? AbortSignal.any([request.signal, signal]) : request.signal
      listener({ ...empty(), loading: true })
      try {
        const suffix = '?incidentId=' + encodeURIComponent(incidentId)
        const [caps, identity, approvalRows, orderRows] = await Promise.all([
          api.request<unknown>('/ticket-capabilities', { signal: actualSignal }),
          api.request<unknown>('/auth/me', { signal: actualSignal }),
          api.request<unknown>('/approvals' + suffix, { signal: actualSignal }),
          api.request<unknown>('/work-orders' + suffix, { signal: actualSignal }),
        ])
        if (disposed || current !== generation || actualSignal.aborted) return
        if (
          !capabilities(caps) ||
          !object(identity) ||
          typeof identity.username !== 'string' ||
          !approvals(approvalRows) ||
          !orders(orderRows)
        )
          throw new ApiError(200, 'INVALID_TICKET_RESPONSE', '审批与工单数据格式不正确')
        listener({
          loading: false,
          capabilities: caps,
          username: identity.username,
          approvals: approvalRows,
          orders: orderRows,
          error: '',
        })
      } catch (cause) {
        if (disposed || current !== generation || actualSignal.aborted) return
        request?.abort()
        listener(empty(ticketErrorMessage(cause)))
        if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) onDenied(cause)
      }
    },
    dispose() {
      disposed = true
      generation++
      request?.abort()
    },
  }
}
