<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, useId } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { formatTime } from '@/utils/presentation'
import ToolEvidencePanel from '@/components/diagnosis/ToolEvidencePanel.vue'
import DiagnosisGraphPanel from '@/components/diagnosis/DiagnosisGraphPanel.vue'
import { toolNameLabel, toolOriginLabel } from '@/api/tools'
import type { TicketCapabilities } from '@/api/tickets'
import {
  createDiagnosisRequest,
  diagnosisLabels,
  diagnosisErrorMessage,
  diagnosisRequestErrorMessage,
  diagnosisTerminal,
  watchDiagnosisProgress,
} from '@/api/diagnosis'
import type {
  DiagnosisProgress,
  DiagnosisSession,
  DiagnosisSnapshot,
  Feedback,
  FeedbackCorrectionInput,
  ModelStatus,
} from '@/api/diagnosis'

const props = defineProps<{ incidentId: string; authorization: string; evidenceOnly?: boolean }>()
const emit = defineEmits<{ expired: [] }>()
const api = createApi(props.authorization)
const controller = new AbortController()
const preview = ref<DiagnosisSnapshot>()
const sessions = ref<DiagnosisSession[]>([])
const selectedId = ref('')
const selected = ref<DiagnosisSession>()
const active = computed(() => sessions.value.find((session) => !diagnosisTerminal(session.status)))
const loading = ref(true),
  saving = ref(false),
  feedbackSaving = ref(false),
  modelChecking = ref(false)
const error = ref(''),
  notice = ref(''),
  reconnecting = ref(false),
  modelStatus = ref<ModelStatus>()
const pending = ref<ReturnType<typeof createDiagnosisRequest>>()
const approvalAssigneeId = ref('')
const ticketCapabilities = ref<TicketCapabilities>()
const canRequestApproval = computed(() => {
  const incident = preview.value?.incident
  const caps = ticketCapabilities.value
  return (
    incident &&
    caps?.canRequest &&
    caps.services.includes(incident.service) &&
    caps.environments.includes(incident.environment) &&
    caps.assignees.length > 0
  )
})
let streamController: AbortController | undefined
let selectionGeneration = 0
const steps = ['QUEUED', 'RETRIEVING', 'GENERATING', 'COMPLETED'] as const
const canStart = computed(
  () =>
    preview.value &&
    !['RESOLVED', 'CLOSED'].includes(preview.value.incident.status) &&
    !active.value &&
    !saving.value &&
    !loading.value,
)
function clearSensitive(): void {
  selectionGeneration++
  streamController?.abort()
  selected.value = undefined
  selectedId.value = ''
  sessions.value = []
  preview.value = undefined
  pending.value = undefined
  modelStatus.value = undefined
  ticketCapabilities.value = undefined
  approvalAssigneeId.value = ''
  notice.value = ''
  reconnecting.value = false
}
function handleError(cause: unknown): void {
  if (controller.signal.aborted) return
  if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) clearSensitive()
  if (cause instanceof ApiError && cause.status === 401) emit('expired')
  else error.value = errorMessage(cause)
}
function put(session: DiagnosisSession): void {
  const rest = sessions.value.filter((item) => item.sessionId !== session.sessionId)
  sessions.value = [session, ...rest].sort((a, b) => b.createdAt.localeCompare(a.createdAt))
}
async function refreshSelected(id: string, generation: number): Promise<boolean> {
  const session = await api.request<DiagnosisSession>('/diagnoses/' + encodeURIComponent(id), {
    signal: controller.signal,
  })
  if (generation !== selectionGeneration || controller.signal.aborted || selectedId.value !== id)
    return true
  put(session)
  selected.value = session
  return diagnosisTerminal(session.status)
}
function stageLabel(stage: string): string {
  const tool = /^TOOL_(.+)_(STARTED|FINISHED)$/.exec(stage)
  if (tool)
    return toolNameLabel(tool[1]!.toLowerCase()) + (tool[2] === 'STARTED' ? '处理中' : '已结束')
  return Object.hasOwn(diagnosisLabels, stage)
    ? diagnosisLabels[stage as keyof typeof diagnosisLabels]
    : '正在处理'
}
function progress(event: DiagnosisProgress, id: string, generation: number): void {
  if (generation !== selectionGeneration || selectedId.value !== id) return
  const session = selected.value
  if (session) {
    selected.value = { ...session, status: event.status, stage: event.stage }
    put(selected.value)
  }
}
function select(session: DiagnosisSession): void {
  const generation = ++selectionGeneration
  streamController?.abort()
  selected.value = undefined
  selectedId.value = session.sessionId
  reconnecting.value = false
  const control = new AbortController()
  streamController = control
  // Cached history never authorizes a report render. Recheck before showing it.
  void (async () => {
    if (await refreshSelected(session.sessionId, generation)) return
    if (control.signal.aborted || generation !== selectionGeneration) return
    await watchDiagnosisProgress({
      sessionId: session.sessionId,
      authorization: props.authorization,
      signal: AbortSignal.any([controller.signal, control.signal]),
      onProgress: (event) => progress(event, session.sessionId, generation),
      refresh: () => refreshSelected(session.sessionId, generation),
      onReconnecting: (value) => {
        if (!control.signal.aborted && generation === selectionGeneration)
          reconnecting.value = value
      },
    })
  })().catch((cause) => {
    if (generation === selectionGeneration) handleError(cause)
  })
}
async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  selected.value = undefined
  streamController?.abort()
  const generation = ++selectionGeneration
  try {
    const [snapshot, history] = await Promise.all([
      api.request<DiagnosisSnapshot>(
        '/incidents/' + encodeURIComponent(props.incidentId) + '/diagnosis-preview',
        { signal: controller.signal },
      ),
      api.request<DiagnosisSession[]>(
        '/incidents/' + encodeURIComponent(props.incidentId) + '/diagnoses',
        { signal: controller.signal },
      ),
    ])
    if (generation !== selectionGeneration || controller.signal.aborted) return
    preview.value = snapshot
    sessions.value = [...history].sort((a, b) => b.createdAt.localeCompare(a.createdAt))
    const target =
      sessions.value.find((session) => session.sessionId === selectedId.value) ??
      active.value ??
      sessions.value[0]
    if (target) select(target)
    else selectedId.value = ''
  } catch (cause) {
    if (generation === selectionGeneration) handleError(cause)
  } finally {
    loading.value = false
  }
}
async function start(): Promise<void> {
  if (!canStart.value || !preview.value) return
  saving.value = true
  const generation = selectionGeneration
  error.value = ''
  notice.value = ''
  const retry =
    selected.value && ['FAILED', 'PARTIAL', 'CANCELLED'].includes(selected.value.status)
      ? selected.value.sessionId
      : undefined
  pending.value ??= createDiagnosisRequest(
    props.authorization,
    props.incidentId,
    preview.value.incident.version,
    retry,
    approvalAssigneeId.value || undefined,
  )
  try {
    const session = await pending.value.submit(controller.signal)
    if (generation !== selectionGeneration || controller.signal.aborted) return
    pending.value = undefined
    put(session)
    select(session)
    notice.value = '诊断任务已创建，关闭面板或刷新页面不会重新启动模型。'
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 409) {
      pending.value = undefined
      await load().catch(handleError)
      error.value = '事件或诊断状态已变化，已刷新上下文。请核对后重新操作。'
    } else {
      if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500)
        pending.value = undefined
      if (cause instanceof ApiError && cause.code.startsWith('DIAGNOSIS_') && cause.status === 429)
        error.value = diagnosisRequestErrorMessage(cause)
      else handleError(cause)
    }
  } finally {
    saving.value = false
  }
}
async function cancel(): Promise<void> {
  if (!selected.value || diagnosisTerminal(selected.value.status) || saving.value) return
  saving.value = true
  const generation = selectionGeneration
  error.value = ''
  try {
    const session = await api.request<DiagnosisSession>(
      '/diagnoses/' + encodeURIComponent(selected.value.sessionId) + '/cancel',
      { method: 'POST', signal: controller.signal },
    )
    if (generation !== selectionGeneration || controller.signal.aborted) return
    put(session)
    select(session)
  } catch (cause) {
    handleError(cause)
  } finally {
    saving.value = false
  }
}
async function feedback(value: Feedback): Promise<void> {
  if (!selected.value || feedbackSaving.value) return
  if (value === 'INACCURATE') {
    openCorrection()
    return
  }
  await submitFeedback({ value })
}
async function submitFeedback(payload: FeedbackCorrectionInput): Promise<boolean> {
  if (!selected.value || feedbackSaving.value) return false
  feedbackSaving.value = true
  const generation = selectionGeneration
  error.value = ''
  try {
    const session = await api.request<DiagnosisSession>(
      '/diagnoses/' + encodeURIComponent(selected.value.sessionId) + '/feedback',
      { method: 'POST', body: JSON.stringify(payload), signal: controller.signal },
    )
    if (generation !== selectionGeneration || controller.signal.aborted) return false
    put(session)
    if (selectedId.value === session.sessionId) selected.value = session
    notice.value = '反馈已保存。'
    return true
  } catch (cause) {
    handleError(cause)
    return false
  } finally {
    feedbackSaving.value = false
  }
}
const correctionOpen = ref(false)
const correctionCandidateId = ref('')
const correctionRootCause = ref('')
const correctionReason = ref('')
const correctionError = ref('')
const correctionCandidates = computed(() => selected.value?.report?.possibleCauses ?? [])
function openCorrection(): void {
  if (!selected.value || selected.value.report === null) return
  correctionCandidateId.value = selected.value.feedbackCandidateId || ''
  correctionRootCause.value = selected.value.confirmedRootCause || ''
  correctionReason.value = selected.value.feedbackReason || ''
  correctionError.value = ''
  correctionOpen.value = true
}
function closeCorrection(): void {
  correctionOpen.value = false
  correctionError.value = ''
}
async function saveCorrection(): Promise<void> {
  const rootCause = correctionRootCause.value.trim()
  const reason = correctionReason.value.trim()
  if (!rootCause && !reason) {
    correctionError.value = '请填写人工确认的最终根因或修正说明。'
    return
  }
  const payload: FeedbackCorrectionInput = { value: 'INACCURATE' }
  if (correctionCandidateId.value) payload.candidateId = correctionCandidateId.value
  if (reason) payload.reason = reason
  if (rootCause) payload.confirmedRootCause = rootCause
  const saved = await submitFeedback(payload)
  if (saved) closeCorrection()
}
async function checkModel(): Promise<void> {
  if (modelChecking.value) return
  modelChecking.value = true
  error.value = ''
  try {
    modelStatus.value = await api.request<ModelStatus>('/diagnosis-model/check', {
      method: 'POST',
      signal: controller.signal,
    })
  } catch (cause) {
    handleError(cause)
  } finally {
    modelChecking.value = false
  }
}
onMounted(() => {
  void load()
  if (!props.evidenceOnly)
    void api
      .request<TicketCapabilities>('/ticket-capabilities', { signal: controller.signal })
      .then((value) => {
        ticketCapabilities.value = value
      })
      .catch((cause) => {
        if (cause instanceof ApiError && cause.status === 401) handleError(cause)
      })
  void api
    .request<ModelStatus>('/diagnosis-model', { signal: controller.signal })
    .then((value) => {
      modelStatus.value = value
    })
    .catch((cause) => {
      if (!(cause instanceof ApiError && cause.status === 403)) handleError(cause)
    })
})
onUnmounted(() => {
  controller.abort()
  streamController?.abort()
})
const panelId = useId()
function sourceAnchor(kind: 'tool' | 'knowledge', id: string): string {
  return `${panelId}-${kind}-${encodeURIComponent(id)}`
}
/**
 * 证据锚点必须走浏览器原生 fragment 导航（<a href="#...">），
 * 只有原生锚点导航才会更新 :target；路由守卫会拦下这个 fragment，
 * 因此视图不切换，抽屉保持打开。用脚本改 hash 不会产生 :target。
 */

const confidenceLabels: Record<string, string> = {
  INSUFFICIENT: '证据不足',
  LOW: '低',
  MEDIUM: '中',
  HIGH: '高',
}
const riskLabels: Record<string, string> = { LOW: '低', MEDIUM: '中', HIGH: '高' }
const feedbackLabels: Record<Feedback, string> = {
  HELPFUL: '有帮助',
  INACCURATE: '不准确',
  INSUFFICIENT_EVIDENCE: '证据不足',
}
const availabilityLabels: Record<string, string> = {
  AVAILABLE: '可用',
  UNAVAILABLE: '不可用',
  UNKNOWN: '尚未检测',
}
const modelTitle = computed(() => {
  const status = modelStatus.value
  if (!status) return ''
  return `模型状态 · ${status.model} · ${availabilityLabels[status.availability] || status.availability}`
})
const activeStep = computed(() => {
  const status = selected.value?.status
  if (!status) return 0
  if (status === 'WAITING_APPROVAL' || status === 'RUNNING') return 2
  const index = steps.indexOf(status as (typeof steps)[number])
  return index >= 0 ? index : steps.length
})
const historyOptions = computed(() =>
  sessions.value.map((session) => ({
    value: session.sessionId,
    label: `${formatTime(session.createdAt)} · ${diagnosisLabels[session.status]} · ${session.requestedBy}`,
  })),
)
function onHistoryChange(id: string): void {
  const session = sessions.value.find((item) => item.sessionId === id)
  if (session) select(session)
}
</script>

<template>
  <section class="diagnosis-panel" aria-labelledby="diagnosis-heading">
    <header class="diagnosis-header">
      <div>
        <h3 id="diagnosis-heading">{{ evidenceOnly ? '诊断证据详情' : 'AI 辅助诊断' }}</h3>
        <p>人工辅助模式 · 仅提供排查建议，不自动执行命令或修复操作。</p>
      </div>
      <el-button :disabled="loading || saving" @click="load">刷新诊断</el-button>
    </header>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
    <el-alert
      v-if="notice"
      role="status"
      type="success"
      :title="notice"
      :closable="false"
      show-icon
    />
    <el-skeleton v-if="loading && !preview" :rows="3" animated />
    <el-card v-if="preview && !evidenceOnly" shadow="never" class="diagnosis-preview">
      <h4>诊断前上下文</h4>
      <p>
        将使用 {{ preview.includedAlerts }} 条告警，共 {{ preview.totalAlerts }} 条；服务
        {{ preview.incident.service }}，环境 {{ preview.incident.environment }}，严重度
        {{ preview.incident.severity }}。
      </p>
      <p class="diagnosis-muted">
        {{ formatTime(preview.incident.firstOccurredAt) }} —
        {{ formatTime(preview.incident.lastObservedAt) }} · Incident 版本
        {{ preview.incident.version
        }}<span v-if="preview.truncated"> · 已截取告警，报告将标注范围限制</span>
      </p>
      <el-form v-if="canRequestApproval" label-position="top">
        <el-form-item label="工单责任人（可选，提交诊断建议供人工审批）">
          <el-select v-model="approvalAssigneeId" clearable :disabled="!canStart || !!pending">
            <el-option
              v-for="user in ticketCapabilities?.assignees"
              :key="user"
              :label="user"
              :value="user"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <el-space wrap class="diagnosis-actions">
        <el-button type="primary" :disabled="!canStart" @click="start">
          {{ saving ? '正在提交…' : pending ? '重试提交' : selected ? '重新诊断' : '开始诊断' }}
        </el-button>
        <span v-if="active">当前事件已有进行中的诊断，请等待完成。</span>
        <span v-else-if="['RESOLVED', 'CLOSED'].includes(preview.incident.status)"
          >已恢复或关闭的事件不能启动诊断。</span
        >
      </el-space>
    </el-card>
    <el-collapse v-if="modelStatus && !evidenceOnly" class="diagnosis-model">
      <el-collapse-item name="model" :title="modelTitle">
        <p>
          {{ modelStatus.provider }} · {{ modelStatus.enabled ? '已启用' : '未启用'
          }}<span v-if="modelStatus.lastLatencyMs !== null">
            · 最近耗时 {{ modelStatus.lastLatencyMs }} ms</span
          >
        </p>
        <p v-if="modelStatus.lastCheckedAt">
          最近调用 {{ formatTime(modelStatus.lastCheckedAt)
          }}<span v-if="modelStatus.lastErrorCode"> · {{ modelStatus.lastErrorCode }}</span>
        </p>
        <el-space>
          <el-button :disabled="modelChecking" @click="checkModel">
            {{ modelChecking ? '正在检测…' : '检测模型连接' }}
          </el-button>
          <small>手动检测会调用一次当前配置模型。</small>
        </el-space>
      </el-collapse-item>
    </el-collapse>
    <el-form v-if="sessions.length" class="diagnosis-history" label-position="top">
      <el-form-item label="历史诊断记录">
        <el-select :model-value="selectedId" @change="onHistoryChange">
          <el-option
            v-for="option in historyOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
      </el-form-item>
    </el-form>
    <p v-else-if="!loading" class="diagnosis-muted">暂无历史诊断。点击“开始诊断”后才会调用模型。</p>
    <el-alert
      v-if="selectedId && !selected"
      type="info"
      title="正在重新校验本次诊断的访问权限…"
      :closable="false"
      show-icon
    />
    <DiagnosisGraphPanel
      v-if="!evidenceOnly"
      :key="'graph-' + (selectedId || 'preview')"
      :session-id="selected?.sessionId"
      :authorization="authorization"
      :refresh-token="selected ? selected.status + ':' + selected.stage : ''"
      @denied="handleError"
    />
    <ToolEvidencePanel
      :key="selectedId || 'preview'"
      :session-id="selected?.sessionId"
      :authorization="authorization"
      :service="preview?.incident.service"
      :environment="preview?.incident.environment"
      :status="selected?.status"
      :refresh-token="selected ? selected.status + ':' + selected.stage : ''"
      @denied="handleError"
    />
    <el-card v-if="selected && !evidenceOnly" shadow="never" class="diagnosis-result">
      <el-steps :active="activeStep" finish-status="success" align-center class="diagnosis-stages">
        <el-step v-for="stage in steps" :key="stage" :title="diagnosisLabels[stage]" />
      </el-steps>
      <el-space wrap class="diagnosis-state">
        <strong>{{ diagnosisLabels[selected.status] }}</strong>
        <RouterLink
          v-if="selected.status === 'WAITING_APPROVAL'"
          :to="'/incidents/' + encodeURIComponent(incidentId) + '/tickets'"
          >查看工单审批</RouterLink
        >
        <span>{{ stageLabel(selected.stage) }}</span>
        <el-button v-if="!diagnosisTerminal(selected.status)" :disabled="saving" @click="cancel">
          取消诊断
        </el-button>
      </el-space>
      <el-alert
        v-if="reconnecting && !diagnosisTerminal(selected.status)"
        type="info"
        title="进度连接中断，正在自动恢复；不会重新创建任务。"
        :closable="false"
        show-icon
      />
      <el-descriptions :column="2" border class="diagnosis-meta">
        <el-descriptions-item label="执行人">{{ selected.requestedBy }}</el-descriptions-item>
        <el-descriptions-item label="模型"
          >{{ selected.provider || '—' }} / {{ selected.model || '未调用' }}</el-descriptions-item
        >
        <el-descriptions-item label="Prompt 版本">{{
          selected.promptVersion
        }}</el-descriptions-item>
        <el-descriptions-item label="事件快照版本">{{
          selected.snapshot?.incident?.version ?? '—'
        }}</el-descriptions-item>
        <el-descriptions-item label="创建时间">{{
          formatTime(selected.createdAt)
        }}</el-descriptions-item>
        <el-descriptions-item label="完成时间">{{
          selected.completedAt ? formatTime(selected.completedAt) : '—'
        }}</el-descriptions-item>
      </el-descriptions>
      <p v-if="selected.retryOf" class="diagnosis-muted">
        重试来源 {{ selected.retryOf }} · 第 {{ selected.attempt }} 次尝试
      </p>
      <el-alert
        v-if="selected.evidenceCurrent === false"
        type="error"
        :title="'本次诊断输入证据已撤回、过期或不再有权访问，原报告已停止展示，请重新诊断。'"
        :closable="false"
        show-icon
      />
      <el-alert
        v-if="selected.errorCode"
        type="error"
        :title="diagnosisErrorMessage(selected.errorCode)"
        :closable="false"
        show-icon
      >
        <small>错误码：{{ selected.errorCode }}。原始失败记录与尝试历史已保留。</small>
      </el-alert>
      <template v-if="selected.report && selected.evidenceCurrent !== false">
        <h4>诊断摘要</h4>
        <p class="diagnosis-text">{{ selected.report.summary }}</p>
        <template v-if="selected.report.confirmedFacts?.length">
          <h4>已确认事实</h4>
          <p class="diagnosis-muted">查询窗口限定请求范围，指标值以实际观测时间为准。</p>
          <ul class="diagnosis-sources">
            <li
              v-for="(fact, index) in selected.report.confirmedFacts"
              :key="fact.evidenceId + ':' + index"
            >
              <details>
                <summary>{{ fact.name }} · {{ fact.value }} {{ fact.unit }}</summary>
                <span>
                  {{ fact.service }} · {{ fact.sourceType }} · {{ toolOriginLabel(fact.origin) }}
                </span>
                <span>
                  请求查询窗口
                  <time :datetime="fact.queryStartAt">{{ formatTime(fact.queryStartAt) }}</time>
                  至
                  <time :datetime="fact.queryEndAt">{{ formatTime(fact.queryEndAt) }}</time>
                </span>
                <span>
                  实际观测时间
                  <time :datetime="fact.observedAt">{{ formatTime(fact.observedAt) }}</time>
                </span>
                <small>证据 {{ fact.evidenceId }}</small>
                <a
                  v-if="
                    selected.report.toolSources?.some(
                      (source) => source.evidenceId === fact.evidenceId,
                    )
                  "
                  :href="'#' + sourceAnchor('tool', fact.evidenceId)"
                  class="diagnosis-source-link"
                  >查看工具证据来源</a
                >
              </details>
            </li>
          </ul>
        </template>
        <h4>可能原因 · 尚未确认</h4>
        <el-card
          v-for="(cause, index) in selected.report.possibleCauses"
          :key="index"
          shadow="never"
          class="diagnosis-cause"
        >
          <el-space wrap>
            <strong>{{ cause.title }}</strong>
            <el-tag v-if="cause.hypothesisId" size="small" effect="plain">{{
              cause.hypothesisId
            }}</el-tag>
            <el-tag type="warning" effect="plain"
              >待验证 · 置信度{{
                confidenceLabels[cause.confidenceLabel || cause.confidence || ''] || '未知'
              }}</el-tag
            >
          </el-space>
          <p class="diagnosis-text">{{ cause.reasoningSummary || cause.reason }}</p>
          <p v-if="cause.evidenceSupport" class="diagnosis-text">
            证据支持：<span>{{ cause.evidenceSupport }}</span>
          </p>
          <p
            v-if="
              (cause.contradictingEvidenceIds || cause.refutingEvidenceIds || []).length > 0
            "
            class="diagnosis-muted"
          >
            反驳引用
            {{ (cause.contradictingEvidenceIds || cause.refutingEvidenceIds || []).join('、') }}
          </p>
          <p
            v-if="(cause.supportingEvidenceIds || cause.evidenceIds || []).length > 0"
            class="diagnosis-muted"
          >
            支持引用 {{ (cause.supportingEvidenceIds || cause.evidenceIds || []).join('、') }}
          </p>
          <template v-if="cause.verificationActions?.length">
            <p class="diagnosis-muted">验证动作</p>
            <ul class="diagnosis-sources">
              <li v-for="(item, i) in cause.verificationActions" :key="'va' + i">
                {{ item }}
              </li>
            </ul>
          </template>
          <p v-for="(item, i) in cause.riskWarnings || []" :key="'rw' + i" class="diagnosis-muted">
            风险提示：{{ item }}
          </p>
          <p v-for="(item, i) in cause.unknowns || []" :key="'un' + i" class="diagnosis-muted">
            未知项：{{ item }}
          </p>
        </el-card>
        <el-empty
          v-if="!selected.report.possibleCauses.length"
          description="没有足够知识证据推断可能原因，请人工排查。"
          :image-size="56"
        />
        <h4>人工排查步骤</h4>
        <ol class="diagnosis-checklist">
          <li v-for="step in selected.report.troubleshootingSteps" :key="step.order">
            <strong class="diagnosis-text">{{ step.action }}</strong
            ><el-tag type="warning" effect="plain" size="small" class="diagnosis-tag"
              >风险{{ riskLabels[step.riskLevel] || '未知' }}</el-tag
            >
            <p class="diagnosis-text">预期观察：{{ step.expectedObservation }}</p>
            <template v-if="step.knowledgeCitation">
              <blockquote class="diagnosis-text diagnosis-quote">
                {{ step.knowledgeCitation.quote }}
              </blockquote>
              <a
                v-if="
                  selected.report.knowledgeSources.some(
                    (source) => source.chunkId === step.knowledgeCitation?.chunkId,
                  )
                "
                :href="'#' + sourceAnchor('knowledge', step.knowledgeCitation.chunkId)"
                class="diagnosis-source-link"
                >查看知识来源</a
              >
            </template>
          </li>
        </ol>
        <h4>知识来源</h4>
        <ul class="diagnosis-sources">
          <li
            v-for="source in selected.report.knowledgeSources"
            :id="sourceAnchor('knowledge', source.chunkId)"
            :key="source.chunkId"
            tabindex="-1"
          >
            <strong>{{ source.title }}</strong
            ><span
              >已发布版本 {{ source.versionId }} · 原文第 {{ source.startLine }}—{{
                source.endLine
              }}
              行</span
            ><small>文档 {{ source.documentId }} · 切片 {{ source.chunkId }}</small>
          </li>
        </ul>
        <el-empty
          v-if="!selected.report.knowledgeSources.length"
          description="本次没有可引用的知识来源。"
          :image-size="56"
        />
        <template v-if="selected.report.toolSources?.length">
          <h4>工具证据来源</h4>
          <ul class="diagnosis-sources">
            <li
              v-for="source in selected.report.toolSources"
              :id="sourceAnchor('tool', source.evidenceId)"
              :key="source.evidenceId"
              tabindex="-1"
            >
              <strong>{{ source.sourceType }} · {{ toolOriginLabel(source.origin) }}</strong
              ><span v-if="source.summary">{{ source.summary }}</span
              ><span v-if="source.queryStartAt && source.queryEndAt"
                >请求查询窗口 {{ formatTime(source.queryStartAt) }} 至
                {{ formatTime(source.queryEndAt) }}</span
              ><span v-if="source.observedAt">实际观测时间 {{ formatTime(source.observedAt) }}</span
              ><small>证据 {{ source.evidenceId }} · 调用 {{ source.toolCallId }}</small>
            </li>
          </ul>
        </template>
        <template v-if="selected.report.missingEvidence?.length">
          <h4>缺失证据</h4>
          <ul class="diagnosis-limitations">
            <li v-for="(item, index) in selected.report.missingEvidence" :key="index">
              {{ item }}
            </li>
          </ul>
        </template>
        <h4>未确认事项与限制</h4>
        <ul class="diagnosis-limitations">
          <li v-for="(limitation, index) in selected.report.limitations" :key="index">
            {{ limitation }}
          </li>
        </ul>
        <el-card
          v-if="selected.confirmedRootCause || selected.originalRootCause"
          shadow="never"
          class="diagnosis-correction-result"
        >
          <template v-if="selected.confirmedRootCause">
            <h4>人工确认的最终根因</h4>
            <p class="diagnosis-text">{{ selected.confirmedRootCause }}</p>
          </template>
          <template v-if="selected.originalRootCause">
            <h4>模型原结论（保留，不被覆盖）</h4>
            <p class="diagnosis-text">{{ selected.originalRootCause }}</p>
          </template>
          <p v-if="selected.correctedBy" class="diagnosis-muted">
            修正人 {{ selected.correctedBy
            }}<span v-if="selected.correctedAt"> · {{ formatTime(selected.correctedAt) }}</span>
          </p>
        </el-card>
        <el-space wrap class="diagnosis-feedback">
          <span>这份报告是否有帮助？</span>
          <el-button
            v-for="(label, value) in feedbackLabels"
            :key="value"
            :type="selected.feedback === value ? 'primary' : 'default'"
            :plain="selected.feedback === value"
            :aria-pressed="selected.feedback === value"
            :disabled="feedbackSaving"
            @click="feedback(value)"
          >
            {{ label }}
          </el-button>
          <el-button
            v-if="selected.report.possibleCauses.length || selected.report.summary"
            :disabled="feedbackSaving"
            @click="openCorrection"
          >
            修正根因
          </el-button>
        </el-space>
        <el-card v-if="correctionOpen" shadow="never" class="diagnosis-correction-form">
          <h4>更正候选根因并确认最终根因</h4>
          <el-form label-position="top">
            <el-form-item label="候选原因（可选）">
              <el-select
          v-model="correctionCandidateId"
          clearable
          filterable
          placeholder="选择被更正的候选原因"
        >
          <el-option
            v-for="cause in correctionCandidates"
            :key="cause.hypothesisId || cause.title"
            :label="(cause.hypothesisId ? cause.hypothesisId + ' · ' : '') + cause.title"
            :value="cause.hypothesisId || ''"
          />
        </el-select>
            </el-form-item>
            <el-form-item label="人工确认的最终根因">
              <el-input
                v-model="correctionRootCause"
                type="textarea"
                :rows="2"
                maxlength="1000"
                show-word-limit
                placeholder="例如：数据库慢查询导致连接池耗尽"
              />
            </el-form-item>
            <el-form-item label="修正说明（可选）">
              <el-input
                v-model="correctionReason"
                type="textarea"
                :rows="2"
                maxlength="500"
                show-word-limit
                placeholder="说明修正依据或证据来源"
              />
            </el-form-item>
          </el-form>
          <p v-if="correctionError" class="diagnosis-correction-error">{{ correctionError }}</p>
          <el-space wrap>
            <el-button type="primary" :loading="feedbackSaving" @click="saveCorrection">
              提交修正
            </el-button>
            <el-button :disabled="feedbackSaving" @click="closeCorrection">取消</el-button>
          </el-space>
          <p class="diagnosis-muted">
            原始模型结论和历次修订会保留用于评测，不会被覆盖。
          </p>
        </el-card>
        <el-collapse
          v-if="selected.feedbackRevisions?.length"
          class="diagnosis-revisions"
        >
          <el-collapse-item name="revisions" :title="`修正历史（${selected.feedbackRevisions.length}）`">
            <ul class="diagnosis-limitations">
              <li v-for="rev in selected.feedbackRevisions" :key="rev.revisionNo">
                <strong>第 {{ rev.revisionNo }} 次 · {{ rev.feedbackValue }}</strong>
                <span v-if="rev.candidateId"> · 候选 {{ rev.candidateId }}</span>
                <span v-if="rev.userId"> · {{ rev.userId }}</span>
                <span v-if="rev.createdAt"> · {{ formatTime(rev.createdAt) }}</span>
                <div v-if="rev.confirmedRootCause">确认根因：{{ rev.confirmedRootCause }}</div>
                <div v-if="rev.reason">说明：{{ rev.reason }}</div>
                <div v-if="rev.originalRootCause" class="diagnosis-muted">
                  原结论：{{ rev.originalRootCause }}
                </div>
              </li>
            </ul>
          </el-collapse-item>
        </el-collapse>
      </template>
      <el-empty
        v-else-if="diagnosisTerminal(selected.status)"
        description="本次没有可展示的报告。知识来源撤回、权限变化或任务失败时，历史报告将停止展示。"
        :image-size="56"
      />
    </el-card>
  </section>
</template>

<style scoped>
.diagnosis-panel {
  padding: 20px 24px 32px;
  color: var(--ui-text);
}
.diagnosis-header {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  justify-content: space-between;
}
.diagnosis-header h3 {
  margin: 0 0 8px;
  font-size: 18px;
}
.diagnosis-header p,
.diagnosis-muted {
  color: var(--ui-muted);
  font-size: 12px;
  line-height: 1.7;
}
.diagnosis-preview,
.diagnosis-result {
  margin-top: 18px;
}
.diagnosis-preview {
  background: var(--ui-fill);
}
.diagnosis-preview h4,
.diagnosis-result h4 {
  font-size: 13px;
  margin: 16px 0 10px;
}
.diagnosis-preview h4 {
  margin-top: 0;
}
.diagnosis-preview p {
  font-size: 13px;
  line-height: 1.7;
}
.diagnosis-actions,
.diagnosis-state,
.diagnosis-feedback {
  margin-top: 4px;
}
.diagnosis-actions span,
.diagnosis-state span {
  color: var(--ui-muted);
  font-size: 12px;
}
.diagnosis-history {
  margin-top: 22px;
}
.diagnosis-stages {
  margin: 0 0 20px;
}
.diagnosis-state {
  margin-bottom: 14px;
}
.diagnosis-state strong {
  color: var(--ui-brand);
}
.diagnosis-meta {
  margin-bottom: 14px;
}
.diagnosis-text,
.diagnosis-limitations {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  line-height: 1.8;
  font-size: 13px;
}
.diagnosis-cause {
  border-left: 3px solid var(--ui-warning);
  background: var(--ui-warning-soft);
  margin-bottom: 12px;
}
.diagnosis-cause strong,
.diagnosis-checklist strong {
  font-size: 13px;
}
.diagnosis-tag {
  margin-left: 8px;
}
.diagnosis-cause p {
  margin: 8px 0 0;
}
.diagnosis-checklist {
  padding-left: 22px;
}
.diagnosis-checklist li {
  margin-bottom: 14px;
}
.diagnosis-checklist p {
  color: var(--ui-muted);
  margin: 5px 0 0;
  font-size: 12px;
}
.diagnosis-sources {
  padding: 0;
  list-style: none;
}
.diagnosis-sources li {
  border: 1px solid var(--ui-line);
  padding: 12px;
  border-radius: 8px;
  margin-bottom: 8px;
  overflow-wrap: anywhere;
}
.diagnosis-sources strong,
.diagnosis-sources span,
.diagnosis-sources small {
  display: block;
  font-size: 12px;
  line-height: 1.8;
}
.diagnosis-sources summary {
  cursor: pointer;
  font-size: 13px;
  line-height: 1.8;
}
.diagnosis-sources li:target {
  border-color: var(--ui-brand);
}
.diagnosis-source-link {
  color: var(--ui-brand);
  font-size: 12px;
}
.diagnosis-quote {
  margin: 8px 0;
  padding-left: 10px;
  border-left: 2px solid var(--ui-line);
}
.diagnosis-sources span,
.diagnosis-sources small {
  color: var(--ui-muted);
  font-size: 11px;
}
.diagnosis-model {
  margin-top: 16px;
  font-size: 12px;
  color: var(--ui-muted);
}
.diagnosis-model small {
  margin-left: 8px;
}
.diagnosis-feedback {
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--ui-line);
  font-size: 12px;
}
.diagnosis-correction-result,
.diagnosis-correction-form {
  margin-top: 14px;
  background: var(--ui-fill);
}
.diagnosis-correction-form h4 {
  margin-top: 0;
}
.diagnosis-correction-error {
  color: var(--ui-danger);
  font-size: 12px;
  margin: 0 0 8px;
}
.diagnosis-revisions {
  margin-top: 14px;
}
.diagnosis-revisions h4 {
  margin-top: 14px;
}
@media (max-width: 600px) {
  .diagnosis-panel {
    padding: 16px 12px;
  }
  .diagnosis-header {
    flex-direction: column;
  }
}
</style>
