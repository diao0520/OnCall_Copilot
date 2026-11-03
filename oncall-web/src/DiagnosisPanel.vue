<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from './api'
import { formatTime } from './presentation'
import ToolEvidencePanel from './ToolEvidencePanel.vue'
import { toolOriginLabel } from './tools'
import {
  createDiagnosisRequest,
  diagnosisLabels,
  diagnosisErrorMessage,
  diagnosisTerminal,
  watchDiagnosisProgress,
} from './diagnosis'
import type {
  DiagnosisProgress,
  DiagnosisSession,
  DiagnosisSnapshot,
  Feedback,
  ModelStatus,
} from './diagnosis'

const props = defineProps<{ incidentId: string; authorization: string }>()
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
function progress(event: DiagnosisProgress, id: string, generation: number): void {
  if (generation !== selectionGeneration || selectedId.value !== id) return
  const session = selected.value
  if (session) {
    selected.value = { ...session, status: event.status, stage: event.stage }
    put(selected.value)
  }
  if (diagnosisTerminal(event.status)) {
    void refreshSelected(id, generation).catch((cause) => {
      if (generation === selectionGeneration) handleError(cause)
    })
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
      handleError(cause)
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
  feedbackSaving.value = true
  const generation = selectionGeneration
  error.value = ''
  try {
    const session = await api.request<DiagnosisSession>(
      '/diagnoses/' + encodeURIComponent(selected.value.sessionId) + '/feedback',
      { method: 'POST', body: JSON.stringify({ value }), signal: controller.signal },
    )
    if (generation !== selectionGeneration || controller.signal.aborted) return
    put(session)
    if (selectedId.value === session.sessionId) selected.value = session
    notice.value = '反馈已保存。'
  } catch (cause) {
    handleError(cause)
  } finally {
    feedbackSaving.value = false
  }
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
const confidenceLabels: Record<string, string> = { LOW: '低', MEDIUM: '中', HIGH: '高' }
const riskLabels: Record<string, string> = { LOW: '低', MEDIUM: '中', HIGH: '高' }
const feedbackLabels: Record<Feedback, string> = {
  HELPFUL: '有帮助',
  INACCURATE: '不准确',
  INSUFFICIENT_EVIDENCE: '证据不足',
}
</script>

<template>
  <section class="diagnosis-panel" aria-labelledby="diagnosis-heading">
    <header class="diagnosis-header">
      <div>
        <h3 id="diagnosis-heading">AI 辅助诊断</h3>
        <p>人工辅助模式 · 仅提供排查建议，不自动执行命令或修复操作。</p>
      </div>
      <button class="text-button" :disabled="loading || saving" @click="load">刷新诊断</button>
    </header>
    <p v-if="error" class="error-message" role="alert">{{ error }}</p>
    <p v-if="notice" class="diagnosis-notice" role="status">{{ notice }}</p>
    <p v-if="loading && !preview" role="status">正在加载诊断上下文和历史记录…</p>
    <div v-if="preview" class="diagnosis-preview">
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
      <div class="diagnosis-actions">
        <button class="primary" :disabled="!canStart" @click="start">
          {{ saving ? '正在提交…' : pending ? '重试提交' : selected ? '重新诊断' : '开始诊断' }}
        </button>
        <span v-if="active">当前事件已有进行中的诊断，请等待完成。</span>
        <span v-else-if="['RESOLVED', 'CLOSED'].includes(preview.incident.status)"
          >已恢复或关闭的事件不能启动诊断。</span
        >
      </div>
    </div>
    <details v-if="modelStatus" class="diagnosis-model">
      <summary>
        模型状态 · {{ modelStatus.model }} ·
        {{
          { AVAILABLE: '可用', UNAVAILABLE: '不可用', UNKNOWN: '尚未检测' }[
            modelStatus.availability
          ] || modelStatus.availability
        }}
      </summary>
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
      <button class="text-button" :disabled="modelChecking" @click="checkModel">
        {{ modelChecking ? '正在检测…' : '检测模型连接' }}</button
      ><small>手动检测会调用一次当前配置模型。</small>
    </details>
    <div v-if="sessions.length" class="diagnosis-history">
      <label for="diagnosis-history-select">历史诊断记录</label>
      <select
        id="diagnosis-history-select"
        :value="selectedId"
        @change="
          select(
            sessions.find(
              (session) => session.sessionId === ($event.target as HTMLSelectElement).value,
            )!,
          )
        "
      >
        <option v-for="session in sessions" :key="session.sessionId" :value="session.sessionId">
          {{ formatTime(session.createdAt) }} · {{ diagnosisLabels[session.status] }} ·
          {{ session.requestedBy }}
        </option>
      </select>
    </div>
    <p v-else-if="!loading" class="diagnosis-muted">暂无历史诊断。点击“开始诊断”后才会调用模型。</p>
    <p v-if="selectedId && !selected" class="diagnosis-muted" role="status">
      正在重新校验本次诊断的访问权限…
    </p>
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
    <article v-if="selected" class="diagnosis-result">
      <ol class="diagnosis-stages" aria-label="诊断阶段">
        <li
          v-for="(stage, index) in steps"
          :key="stage"
          :class="{
            current: selected.status === stage,
            done:
              selected.status === 'COMPLETED' ||
              steps.indexOf(selected.status as (typeof steps)[number]) > index,
          }"
        >
          {{ diagnosisLabels[stage] }}
        </li>
      </ol>
      <div class="diagnosis-state" role="status">
        <strong>{{ diagnosisLabels[selected.status] }}</strong
        ><span>{{
          diagnosisLabels[selected.stage as keyof typeof diagnosisLabels] || '正在处理'
        }}</span
        ><button
          v-if="!diagnosisTerminal(selected.status)"
          class="text-button"
          :disabled="saving"
          @click="cancel"
        >
          取消诊断
        </button>
      </div>
      <p
        v-if="reconnecting && !diagnosisTerminal(selected.status)"
        class="diagnosis-muted"
        role="status"
      >
        进度连接中断，正在自动恢复；不会重新创建任务。
      </p>
      <dl class="diagnosis-meta">
        <div>
          <dt>执行人</dt>
          <dd>{{ selected.requestedBy }}</dd>
        </div>
        <div>
          <dt>模型</dt>
          <dd>{{ selected.provider || '—' }} / {{ selected.model || '未调用' }}</dd>
        </div>
        <div>
          <dt>Prompt 版本</dt>
          <dd>{{ selected.promptVersion }}</dd>
        </div>
        <div>
          <dt>事件快照版本</dt>
          <dd>{{ selected.snapshot?.incident?.version ?? '—' }}</dd>
        </div>
        <div>
          <dt>创建时间</dt>
          <dd>{{ formatTime(selected.createdAt) }}</dd>
        </div>
        <div>
          <dt>完成时间</dt>
          <dd>{{ selected.completedAt ? formatTime(selected.completedAt) : '—' }}</dd>
        </div>
      </dl>
      <p v-if="selected.retryOf" class="diagnosis-muted">
        重试来源 {{ selected.retryOf }} · 第 {{ selected.attempt }} 次尝试
      </p>
      <p v-if="selected.evidenceCurrent === false" class="diagnosis-failure">
        本次诊断输入证据已撤回、过期或不再有权访问，原报告已停止展示，请重新诊断。
      </p>
      <p v-if="selected.errorCode" class="diagnosis-failure">
        {{ diagnosisErrorMessage(selected.errorCode) }}
        <small>错误码：{{ selected.errorCode }}。原始失败记录与尝试历史已保留。</small>
      </p>
      <template v-if="selected.report">
        <h4>诊断摘要</h4>
        <p class="diagnosis-text">{{ selected.report.summary }}</p>
        <h4>可能原因 · 尚未确认</h4>
        <article
          v-for="(cause, index) in selected.report.possibleCauses"
          :key="index"
          class="diagnosis-cause"
        >
          <strong>{{ cause.title }}</strong
          ><span class="diagnosis-tag"
            >待验证 · 置信度{{ confidenceLabels[cause.confidence] || '未知' }}</span
          >
          <p class="diagnosis-text">{{ cause.reason }}</p>
          <p v-if="cause.evidenceIds.length" class="diagnosis-muted">
            引用 {{ cause.evidenceIds.join('、') }}
          </p>
        </article>
        <p v-if="!selected.report.possibleCauses.length" class="diagnosis-muted">
          没有足够知识证据推断可能原因，请人工排查。
        </p>
        <h4>人工排查步骤</h4>
        <ol class="diagnosis-checklist">
          <li v-for="step in selected.report.troubleshootingSteps" :key="step.order">
            <strong class="diagnosis-text">{{ step.action }}</strong
            ><span class="diagnosis-tag">风险{{ riskLabels[step.riskLevel] || '未知' }}</span>
            <p class="diagnosis-text">预期观察：{{ step.expectedObservation }}</p>
          </li>
        </ol>
        <h4>知识来源</h4>
        <ul class="diagnosis-sources">
          <li v-for="source in selected.report.knowledgeSources" :key="source.chunkId">
            <strong>{{ source.title }}</strong
            ><span
              >已发布版本 {{ source.versionId }} · 原文第 {{ source.startLine }}—{{
                source.endLine
              }}
              行</span
            ><small>文档 {{ source.documentId }} · 切片 {{ source.chunkId }}</small>
          </li>
        </ul>
        <p v-if="!selected.report.knowledgeSources.length" class="diagnosis-muted">
          本次没有可引用的知识来源。
        </p>
        <template v-if="selected.report.toolSources?.length">
          <h4>工具证据来源</h4>
          <ul class="diagnosis-sources">
            <li v-for="source in selected.report.toolSources" :key="source.evidenceId">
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
        <h4>未确认事项与限制</h4>
        <ul class="diagnosis-limitations">
          <li v-for="(limitation, index) in selected.report.limitations" :key="index">
            {{ limitation }}
          </li>
        </ul>
        <div class="diagnosis-feedback" aria-label="诊断反馈">
          <span>这份报告是否有帮助？</span
          ><button
            v-for="(label, value) in feedbackLabels"
            :key="value"
            class="text-button"
            :class="{ chosen: selected.feedback === value }"
            :aria-pressed="selected.feedback === value"
            :disabled="feedbackSaving"
            @click="feedback(value)"
          >
            {{ label }}
          </button>
        </div>
      </template>
      <p v-else-if="diagnosisTerminal(selected.status)" class="diagnosis-muted">
        本次没有可展示的报告。知识来源撤回、权限变化或任务失败时，历史报告将停止展示。
      </p>
    </article>
  </section>
</template>

<style scoped>
.diagnosis-panel {
  padding: 20px 24px 32px;
  color: var(--ink, #223047);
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
  color: #65748a;
  font-size: 12px;
  line-height: 1.7;
}
.diagnosis-preview,
.diagnosis-result {
  margin-top: 18px;
  padding: 18px;
  border: 1px solid #dce4ec;
  border-radius: 12px;
  background: #fff;
}
.diagnosis-preview {
  background: #f4f8fc;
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
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}
.diagnosis-actions span,
.diagnosis-state span {
  color: #65748a;
  font-size: 12px;
}
.diagnosis-history {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 22px;
}
.diagnosis-history label {
  font-weight: 600;
  font-size: 13px;
}
.diagnosis-history select {
  padding: 10px;
  width: 100%;
  border: 1px solid #dce4ec;
  border-radius: 8px;
  background: #fff;
  color: inherit;
}
.diagnosis-stages {
  display: flex;
  gap: 6px;
  padding: 0;
  margin: 0 0 20px;
  list-style: none;
}
.diagnosis-stages li {
  flex: 1;
  border-top: 3px solid #dce4ec;
  padding-top: 8px;
  font-size: 12px;
  color: #77859a;
}
.diagnosis-stages li.current,
.diagnosis-stages li.done {
  border-color: #0a8278;
  color: #086e66;
}
.diagnosis-state strong {
  color: #086e66;
}
.diagnosis-meta {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  padding-bottom: 14px;
  border-bottom: 1px solid #e8edf3;
}
.diagnosis-meta dt {
  font-size: 11px;
  color: #77859a;
}
.diagnosis-meta dd {
  margin: 5px 0 0;
  font-size: 12px;
  overflow-wrap: anywhere;
}
.diagnosis-text,
.diagnosis-limitations {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  line-height: 1.8;
  font-size: 13px;
}
.diagnosis-cause {
  border-left: 3px solid #d8b86e;
  padding: 8px 12px;
  margin-bottom: 12px;
  background: #fcfaf4;
}
.diagnosis-cause strong,
.diagnosis-checklist strong {
  font-size: 13px;
}
.diagnosis-tag {
  display: inline-block;
  font-size: 10px;
  color: #866a2f;
  background: #f4ebd6;
  border-radius: 5px;
  padding: 3px 6px;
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
  color: #65748a;
  margin: 5px 0 0;
  font-size: 12px;
}
.diagnosis-sources {
  padding: 0;
  list-style: none;
}
.diagnosis-sources li {
  border: 1px solid #e5ebf1;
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
.diagnosis-sources span,
.diagnosis-sources small {
  color: #65748a;
  font-size: 11px;
}
.diagnosis-notice {
  color: #086e66;
  font-size: 12px;
  line-height: 1.7;
}
.diagnosis-failure {
  padding: 10px;
  border-radius: 6px;
  background: #fff3ef;
  color: #9b4b36;
  font-size: 12px;
  overflow-wrap: anywhere;
}
.diagnosis-feedback {
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid #e8edf3;
  font-size: 12px;
}
.diagnosis-feedback .chosen {
  color: #086e66;
  background: #e9f5f2;
}
.diagnosis-model {
  margin-top: 16px;
  font-size: 12px;
  color: #65748a;
}
.diagnosis-model summary {
  cursor: pointer;
  line-height: 1.8;
}
.diagnosis-model small {
  margin-left: 8px;
}
@media (max-width: 600px) {
  .diagnosis-panel {
    padding: 16px 12px;
  }
  .diagnosis-preview,
  .diagnosis-result {
    padding: 12px;
  }
  .diagnosis-meta {
    grid-template-columns: 1fr;
  }
  .diagnosis-header {
    flex-direction: column;
  }
}
</style>
