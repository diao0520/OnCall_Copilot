import { ApiError, createApi, errorMessage } from '@/api/client'
import type { Incident } from '@/types'
import type { ReportToolSource } from '@/api/tools'

export type DiagnosisStatus =
  | 'QUEUED'
  | 'RETRIEVING'
  | 'GENERATING'
  | 'RUNNING'
  | 'WAITING_APPROVAL'
  | 'COMPLETED'
  | 'FAILED'
  | 'PARTIAL'
  | 'CANCELLED'
export interface DiagnosisSnapshot {
  incident: Incident
  alerts: {
    eventId: string
    title: string
    alertName: string
    severity: string
    status: string
    instance: string | null
    occurredAt: string
  }[]
  totalAlerts: number
  includedAlerts: number
  truncated: boolean
}
export interface KnowledgeSource {
  documentId: string
  versionId: string
  chunkId: string
  title: string
  startLine: number
  endLine: number
}
export interface DiagnosisReport {
  summary: string
  confirmedFacts?: {
    evidenceId: string
    sourceType: string
    origin: string
    service: string
    name: string
    value: string
    unit: string
    queryStartAt: string
    queryEndAt: string
    observedAt: string
  }[]
  possibleCauses: {
    title: string
    confidenceLabel?: string
    confidence?: string
    reasoningSummary?: string
    reason?: string
    supportingEvidenceIds?: string[]
    evidenceIds?: string[]
    evidenceSupport?: string
    hypothesisId?: string
    contradictingEvidenceIds?: string[]
    refutingEvidenceIds?: string[]
    verificationActions?: string[]
    riskWarnings?: string[]
    unknowns?: string[]
  }[]
  troubleshootingSteps: {
    order: number
    action: string
    expectedObservation: string
    riskLevel: string
    knowledgeCitation?: { chunkId: string; quote: string }
  }[]
  knowledgeSources: KnowledgeSource[]
  toolSources?: ReportToolSource[]
  missingEvidence?: string[]
  limitations: string[]
}
export type Feedback = 'HELPFUL' | 'INACCURATE' | 'INSUFFICIENT_EVIDENCE'
export interface FeedbackRevision {
  revisionNo: number
  userId: string
  feedbackValue: string
  candidateId: string | null
  confirmedRootCause: string | null
  reason: string | null
  originalRootCause: string | null
  createdAt: string
}
export interface FeedbackCorrectionInput {
  value: Feedback
  candidateId?: string
  reason?: string
  confirmedRootCause?: string
}
export interface DiagnosisSession {
  sessionId: string
  incidentId: string
  status: DiagnosisStatus
  stage: string
  requestedBy: string
  createdAt: string
  completedAt: string | null
  errorCode: string | null
  retryOf: string | null
  attempt: number
  model: string | null
  provider: string | null
  promptVersion: string
  snapshot: DiagnosisSnapshot
  evidence: unknown[]
  report: DiagnosisReport | null
  feedback: string | null
  feedbackCandidateId?: string | null
  feedbackReason?: string | null
  confirmedRootCause?: string | null
  originalRootCause?: string | null
  correctedBy?: string | null
  correctedAt?: string | null
  feedbackRevisions?: FeedbackRevision[]
  evidenceCurrent: boolean
}
export interface ModelStatus {
  enabled: boolean
  provider: string
  model: string
  availability: string
  lastLatencyMs: number | null
  lastErrorCode: string | null
  lastCheckedAt: string | null
}
export interface DiagnosisProgress {
  sequence: number
  status: DiagnosisStatus
  stage: string
  occurredAt: string
}
export const diagnosisLabels: Record<DiagnosisStatus, string> = {
  QUEUED: '排队中',
  RETRIEVING: '检索知识',
  GENERATING: '生成报告',
  RUNNING: '恢复诊断',
  WAITING_APPROVAL: '等待工单审批',
  COMPLETED: '已完成',
  FAILED: '失败',
  PARTIAL: '部分结果',
  CANCELLED: '已取消',
}
const diagnosisFailureMessages: Readonly<Record<string, string>> = {
  DIAGNOSIS_INVALID_TOOL_PLAN: '模型返回的工具计划未通过安全校验，任务已停止，请重试诊断。',
  TOOL_SELECTION_INVALID: '工具选择未通过安全校验，未执行未授权查询。',
  DIAGNOSIS_GRAPH_VERSION_CHANGED: '诊断编排配置已更新，当前任务已停止，请重新诊断。',
  DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED:
    '诊断已达到执行时限，已有尝试记录已保留，请检查模型与数据服务后重新诊断。',
  DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED:
    '诊断执行预算已用尽，已有尝试记录已保留，请查看缺失证据后重新诊断。',
  DIAGNOSIS_GRAPH_NODE_RUNNING: '当前诊断阶段仍在执行，请刷新状态后查看结果。',
  DIAGNOSIS_GRAPH_STALE_CLAIM: '当前执行实例已失去任务归属，结果未被覆盖，请刷新查看接管后的状态。',
  DIAGNOSIS_EXECUTION_INTERRUPTED:
    '诊断执行中断，外部请求结果无法确认，原尝试记录已保留，请重新诊断。',
  DIAGNOSIS_REPORT_EMPTY: '模型没有返回有效报告，结果已拒绝，请核查模型后重新诊断。',
  DIAGNOSIS_REPORT_TOO_LARGE: '模型报告超出长度限制，结果已拒绝，请核查输出配置。',
  DIAGNOSIS_REPORT_JSON_INVALID: '模型报告不是合法的单份 JSON，结果已拒绝，请重新诊断。',
  DIAGNOSIS_REPORT_JSON_TRAILING: '模型报告包含多余的 JSON 或尾随内容，结果已拒绝。',
  DIAGNOSIS_REPORT_FIELDS_INVALID: '模型报告缺少必要字段或包含未知字段，结果已拒绝。',
  DIAGNOSIS_REPORT_ARRAY_INVALID: '模型报告的列表类型或数量不符合约定，结果已拒绝。',
  DIAGNOSIS_REPORT_TEXT_INVALID: '模型报告的文本类型、内容或长度不符合约定，结果已拒绝。',
  DIAGNOSIS_REPORT_ENUM_INVALID: '模型报告的置信等级或风险等级不符合约定，结果已拒绝。',
  DIAGNOSIS_REPORT_STEP_ORDER_INVALID: '模型报告的排查步骤编号不连续，结果已拒绝。',
  DIAGNOSIS_REPORT_REFERENCE_UNKNOWN: '模型报告引用了本次授权证据之外的来源，结果已拒绝。',
  DIAGNOSIS_REPORT_REFERENCE_DUPLICATE: '模型报告包含重复的证据引用，结果已拒绝。',
  DIAGNOSIS_REPORT_EVIDENCE_INVALID: '诊断证据上下文不符合约定，请核对知识权限及版本后重新诊断。',
  INVALID_DIAGNOSIS_REPORT: '模型报告未通过结构或引用校验，结果已拒绝，请核查后重新诊断。',
  LLM_INCOMPLETE_OUTPUT: '模型输出未完整结束，结果已拒绝，请核查输出预算后重新诊断。',
  LLM_UNAVAILABLE: '模型服务暂不可用，请核查本地服务或当前提供方配置后重新诊断。',
  LLM_NOT_CONFIGURED: '诊断模型尚未启用，请由管理员检查模型配置。',
  APPROVAL_EXPIRED: '工单审批已过期，诊断报告仍可查看。',
  APPROVAL_REJECTED: '工单审批未通过，诊断报告仍可查看。',
  APPROVAL_CANCELLED: '工单审批已取消。',
  DIAGNOSIS_EVIDENCE_REVOKED: '知识来源已撤回、过期或权限已变化，原报告已隐藏，请重新诊断。',
  DIAGNOSIS_KNOWLEDGE_INSUFFICIENT: '缺少已发布且可访问的知识证据，仅提供人工核查清单。',
  DIAGNOSIS_EVIDENCE_INSUFFICIENT: '已有可参考的 Runbook，现有证据仍不足以确认根因。',
}
export function diagnosisErrorMessage(code: string | null): string {
  if (code && Object.hasOwn(diagnosisFailureMessages, code)) return diagnosisFailureMessages[code]!
  return '暂时无法完成诊断，请核对服务和任务状态后重试。'
}
const diagnosisRequestMessages: Readonly<Record<string, string>> = {
  DIAGNOSIS_USER_DAILY_LIMIT:
    '当前账户今日诊断次数已达上限，事件仍可正常处理，请稍后由管理员调整配额后再试。',
  DIAGNOSIS_ENVIRONMENT_DAILY_LIMIT:
    '当前环境今日诊断次数已达上限，事件仍可正常处理，请稍后由管理员调整配额后再试。',
  DIAGNOSIS_TEAM_DAILY_LIMIT:
    '该事件所属团队今日诊断次数已达上限，事件仍可正常处理，请稍后由管理员调整配额后再试。',
  DIAGNOSIS_INCIDENT_COOLDOWN:
    '同一事件刚刚发起过诊断，冷却时间内请查看已有诊断记录，或由有权用户显式重试。',
  DIAGNOSIS_INCIDENT_RATE_LIMIT: '该事件近一小时诊断次数已达上限，请稍后重试或查看已有诊断记录。',
  AGENT_BUDGET_EXCEEDED:
    '诊断模型成本预算已达上限，已暂停新建自动诊断；事件仍可正常处理，可转人工排查或由管理员调整预算后再试。',
  DIAGNOSIS_QUEUE_FULL: '当前诊断队列已满，事件仍可正常处理，请稍后重试。',
  DIAGNOSIS_RETRY_LIMIT: '该诊断重试链已达 3 次上限，请基于现有证据人工核查。',
}
export function diagnosisRequestErrorMessage(error: unknown): string {
  if (error instanceof ApiError && Object.hasOwn(diagnosisRequestMessages, error.code)) {
    const suffix = error.requestId ? '（请求编号：' + error.requestId + '）' : ''
    return diagnosisRequestMessages[error.code]! + suffix
  }
  return errorMessage(error)
}
export function diagnosisTerminal(status: string): boolean {
  return ['COMPLETED', 'FAILED', 'PARTIAL', 'CANCELLED'].includes(status)
}
export function createDiagnosisRequest(
  authorization: string,
  incidentId: string,
  expectedVersion: number,
  retryOf?: string,
  approvalAssigneeId?: string,
) {
  const key = crypto.randomUUID()
  const payload = JSON.stringify({
    expectedVersion,
    ...(retryOf ? { retryOf } : {}),
    ...(approvalAssigneeId ? { approvalAssigneeId } : {}),
  })
  return {
    key,
    submit: (signal?: AbortSignal) =>
      createApi(authorization).request<DiagnosisSession>(
        '/incidents/' + encodeURIComponent(incidentId) + '/diagnoses',
        { method: 'POST', headers: { 'Idempotency-Key': key }, body: payload, signal },
      ),
  }
}

// Stateful decoder retains partial lines and deduplicates replayed sequence IDs.
export class SseProgressDecoder {
  private buffer = ''
  private lastSequence: number
  constructor(after = 0) {
    this.lastSequence = after
  }
  push(part: string): DiagnosisProgress[] {
    this.buffer += part
    if (this.buffer.length > 65536) throw new Error('诊断进度事件过大')
    const events: DiagnosisProgress[] = []
    let match = /\r?\n\r?\n/.exec(this.buffer)
    while (match) {
      const block = this.buffer.slice(0, match.index)
      this.buffer = this.buffer.slice(match.index + match[0].length)
      let event = 'progress',
        id: string | undefined
      const data: string[] = []
      for (const line of block.split(/\r?\n/)) {
        if (line.startsWith(':')) continue
        const colon = line.indexOf(':')
        if (colon < 0) continue
        const field = line.slice(0, colon),
          value = line.slice(colon + 1).replace(/^ /, '')
        if (field === 'event') event = value
        if (field === 'id') id = value
        if (field === 'data') data.push(value)
      }
      if (['progress', 'tool', 'terminal'].includes(event) && data.length) {
        const parsed: unknown = JSON.parse(data.join('\n'))
        if (!parsed || typeof parsed !== 'object') throw new Error('诊断进度格式不正确')
        const value = parsed as Partial<DiagnosisProgress>
        if (
          !Number.isSafeInteger(value.sequence) ||
          (value.sequence ?? 0) < 1 ||
          !value.status ||
          !Object.hasOwn(diagnosisLabels, value.status) ||
          typeof value.stage !== 'string' ||
          typeof value.occurredAt !== 'string' ||
          (id !== undefined && id !== String(value.sequence))
        )
          throw new Error('诊断进度格式不正确')
        if (value.sequence! > this.lastSequence) {
          this.lastSequence = value.sequence!
          events.push(value as DiagnosisProgress)
        }
      }
      match = /\r?\n\r?\n/.exec(this.buffer)
    }
    return events
  }
}
function abortableWait(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve) => {
    if (signal.aborted) {
      resolve()
      return
    }
    const finish = () => {
      clearTimeout(timer)
      signal.removeEventListener('abort', finish)
      resolve()
    }
    const timer = setTimeout(finish, ms)
    signal.addEventListener('abort', finish, { once: true })
  })
}
export async function watchDiagnosisProgress(options: {
  sessionId: string
  authorization: string
  signal: AbortSignal
  onProgress: (event: DiagnosisProgress) => void
  refresh: () => Promise<boolean>
  onReconnecting?: (reconnecting: boolean) => void
  wait?: (ms: number, signal: AbortSignal) => Promise<void>
}): Promise<void> {
  let after = 0,
    attempts = 0
  const wait = options.wait ?? abortableWait
  while (!options.signal.aborted) {
    const connection = new AbortController()
    const idleTimeout = 35000
    let idle = setTimeout(() => connection.abort(), idleTimeout)
    let terminal = false
    try {
      const headers = new Headers({
        Authorization: options.authorization,
        Accept: 'text/event-stream',
        'Last-Event-ID': String(after),
      })
      const response = await fetch(
        '/api/v1/diagnoses/' + encodeURIComponent(options.sessionId) + '/events?after=' + after,
        {
          headers,
          signal: AbortSignal.any([options.signal, connection.signal]),
          credentials: 'omit',
          cache: 'no-store',
        },
      )
      if (!response.ok)
        throw new ApiError(
          response.status,
          'DIAGNOSIS_STREAM_ERROR',
          response.status === 401 ? '登录已失效，请重新登录' : '暂时无法读取诊断进度',
        )
      if (!response.headers.get('Content-Type')?.includes('text/event-stream') || !response.body)
        throw new Error('诊断进度格式不正确')
      options.onReconnecting?.(false)
      const reader = response.body.getReader(),
        text = new TextDecoder(),
        decoder = new SseProgressDecoder(after)
      try {
        while (!options.signal.aborted) {
          const chunk = await reader.read()
          if (chunk.done) break
          clearTimeout(idle)
          idle = setTimeout(() => connection.abort(), idleTimeout)
          for (const event of decoder.push(text.decode(chunk.value, { stream: true }))) {
            after = event.sequence
            options.onProgress(event)
            terminal ||= diagnosisTerminal(event.status)
          }
          if (terminal) break
        }
      } finally {
        await reader.cancel().catch(() => {})
        reader.releaseLock()
      }
      attempts = 0
    } catch (cause: unknown) {
      if (options.signal.aborted) return
      if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) throw cause
      options.onReconnecting?.(true)
      attempts++
    } finally {
      clearTimeout(idle)
      connection.abort()
    }
    if (options.signal.aborted) return
    try {
      if (await options.refresh()) return
    } catch (cause: unknown) {
      if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) throw cause
      options.onReconnecting?.(true)
      attempts++
    }
    await wait(Math.min(1000 * 2 ** Math.min(attempts, 4), 15000), options.signal)
  }
}
