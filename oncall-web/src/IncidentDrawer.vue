<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from './api'
import { actionLabels, formatTime, nextActions, statusLabels } from './presentation'
import type { Alert, Incident, TimelineEntry } from './types'
import DiagnosisPanel from './DiagnosisPanel.vue'
const props = defineProps<{ incidentId: string; authorization: string }>()
const emit = defineEmits<{ close: []; updated: []; expired: [] }>()
const dialog = ref<HTMLDialogElement>()
const incident = ref<Incident>()
const timeline = ref<TimelineEntry[]>([])
const alerts = ref<Alert[]>([])
const loading = ref(true)
const saving = ref(false)
const error = ref('')
const reason = ref('')
const tab = ref<'timeline' | 'alerts' | 'diagnosis'>('timeline')
const success = ref('')
const action = computed(() => (incident.value ? nextActions[incident.value.status] : undefined))
const controller = new AbortController()
const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
const api = createApi(props.authorization)
function reportError(cause: unknown): void {
  if (controller.signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) emit('expired')
  else error.value = errorMessage(cause)
}
async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const base = '/incidents/' + encodeURIComponent(props.incidentId)
    const results = await Promise.all([
      api.request<Incident>(base, { signal: controller.signal }),
      api.request<TimelineEntry[]>(base + '/timeline', { signal: controller.signal }),
      api.request<Alert[]>(base + '/alerts', { signal: controller.signal }),
    ])
    incident.value = results[0]
    timeline.value = results[1]
    alerts.value = results[2]
  } catch (cause: unknown) {
    reportError(cause)
  } finally {
    loading.value = false
  }
}
async function transition(): Promise<void> {
  if (!incident.value || !action.value || !reason.value.trim() || saving.value) return
  saving.value = true
  error.value = ''
  success.value = ''
  try {
    const label = actionLabels[action.value]
    await api.request<Incident>(
      '/incidents/' + encodeURIComponent(props.incidentId) + '/transitions',
      {
        method: 'POST',
        headers: { 'Idempotency-Key': crypto.randomUUID() },
        body: JSON.stringify({
          action: action.value,
          expectedVersion: incident.value.version,
          reason: reason.value.trim(),
        }),
        signal: controller.signal,
      },
    )
    reason.value = ''
    success.value = label + '成功'
    emit('updated')
    await load()
  } catch (cause: unknown) {
    if (cause instanceof ApiError && cause.status === 409) {
      await load()
      error.value = '事件已发生变化，已更新详情。请检查最新状态后重新操作。'
    } else reportError(cause)
  } finally {
    saving.value = false
  }
}
function onBackdrop(event: MouseEvent): void {
  if (event.target === dialog.value) emit('close')
}
onMounted(() => {
  dialog.value?.showModal()
  void load()
})
onUnmounted(() => {
  controller.abort()
  previousFocus?.focus()
})
</script>

<template>
  <dialog
    ref="dialog"
    class="incident-dialog"
    aria-labelledby="detail-title"
    @cancel.prevent="emit('close')"
    @click="onBackdrop"
  >
    <div class="drawer-shell">
      <header class="drawer-header">
        <div>
          <span class="eyebrow">INCIDENT DETAIL</span>
          <h2 id="detail-title">事件详情</h2>
        </div>
        <button class="close-button" aria-label="关闭详情" @click="emit('close')">×</button>
      </header>
      <p v-if="error" class="error-message drawer-message" role="alert">
        {{ error }} <button v-if="!incident" class="text-button" @click="load">重试</button>
      </p>
      <p v-if="success" class="success-message drawer-message" role="status">{{ success }}</p>
      <div v-if="loading && !incident" class="empty-state" role="status">
        <span class="empty-icon spinning">◌</span>
        <p>正在加载事件详情…</p>
      </div>
      <template v-else-if="incident">
        <section class="detail-overview">
          <div class="detail-badges">
            <span class="severity" :class="incident.severity.toLowerCase()"
              ><span></span>{{ incident.severity }}</span
            ><span class="status-badge" :class="incident.status.toLowerCase()">{{
              statusLabels[incident.status] || incident.status
            }}</span
            ><span class="env-badge">{{ incident.environment }}</span>
          </div>
          <h3>{{ incident.title }}</h3>
          <p class="detail-id">{{ incident.incidentId }}</p>
          <dl class="detail-grid">
            <div>
              <dt>所属服务</dt>
              <dd>{{ incident.service }}</dd>
            </div>
            <div>
              <dt>责任人</dt>
              <dd>{{ incident.assigneeId || '待分配' }}</dd>
            </div>
            <div>
              <dt>集群 / 命名空间</dt>
              <dd>{{ incident.cluster }} / {{ incident.namespace || '—' }}</dd>
            </div>
            <div>
              <dt>关联告警</dt>
              <dd>{{ incident.alertCount }} 条</dd>
            </div>
            <div>
              <dt>首次发生</dt>
              <dd>{{ formatTime(incident.firstOccurredAt) }}</dd>
            </div>
            <div>
              <dt>最近观测</dt>
              <dd>{{ formatTime(incident.lastObservedAt) }}</dd>
            </div>
          </dl>
        </section>
        <form v-if="action" class="action-panel" @submit.prevent="transition">
          <h3>下一步 · {{ actionLabels[action] }}</h3>
          <label for="action-reason">处理说明</label
          ><textarea
            id="action-reason"
            v-model="reason"
            required
            maxlength="1000"
            rows="3"
            :placeholder="
              action === 'MARK_MITIGATED' ? '说明缓解措施、效果及剩余风险' : '记录认领或调查说明'
            "
          />
          <div>
            <small>变更将记录至事件时间线</small
            ><button class="primary" :disabled="saving || loading || !reason.trim()">
              {{ saving ? '正在提交…' : actionLabels[action] }}
            </button>
          </div>
        </form>
        <div v-else class="detail-notice">
          {{
            incident.status === 'MITIGATED'
              ? '已记录缓解措施。完成恢复验证后，方可进入恢复与关闭流程。'
              : '当前状态无可执行的下一步操作。'
          }}
        </div>
        <section class="detail-history">
          <div class="detail-tabs">
            <button
              :class="{ active: tab === 'timeline' }"
              :aria-pressed="tab === 'timeline'"
              @click="tab = 'timeline'"
            >
              活动时间线 <span>{{ timeline.length }}</span></button
            ><button
              :class="{ active: tab === 'alerts' }"
              :aria-pressed="tab === 'alerts'"
              @click="tab = 'alerts'"
            >
              关联告警 <span>{{ alerts.length }}</span></button
            ><button
              :class="{ active: tab === 'diagnosis' }"
              :aria-pressed="tab === 'diagnosis'"
              @click="tab = 'diagnosis'"
            >
              AI 诊断</button
            ><button class="text-button" :disabled="loading" @click="load">刷新</button>
          </div>
          <template v-if="tab === 'timeline'"
            ><ol v-if="timeline.length" class="timeline">
              <li v-for="entry in timeline" :key="entry.id">
                <span class="timeline-point"></span>
                <div>
                  <div class="timeline-meta">
                    <strong>{{ entry.eventType }}</strong
                    ><time>{{ formatTime(entry.occurredAt) }}</time>
                  </div>
                  <p>{{ entry.summary }}</p>
                  <small>{{ entry.actorId || '系统' }}</small>
                </div>
              </li>
            </ol>
            <p v-else class="detail-empty">暂无活动记录</p></template
          ><template v-else-if="tab === 'alerts'"
            ><div v-if="alerts.length" class="alert-list">
              <article v-for="alert in alerts" :key="alert.eventId">
                <div>
                  <strong>{{ alert.sourceEventId }}</strong
                  ><span class="env-badge">{{ alert.status }}</span>
                </div>
                <p>
                  {{ alert.instance || '未提供实例' }} <span>· {{ alert.severity }}</span>
                </p>
                <small>{{ formatTime(alert.occurredAt) }}</small>
              </article>
            </div>
            <p v-else class="detail-empty">暂无关联告警</p></template
          >
          <DiagnosisPanel
            v-if="tab === 'diagnosis'"
            :incident-id="incidentId"
            :authorization="authorization"
            @expired="emit('expired')"
          />
        </section>
      </template>
    </div>
  </dialog>
</template>
