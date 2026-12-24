<script setup lang="ts">
import { computed, defineAsyncComponent, h, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import type { AsyncComponentLoader, Component } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { actionLabels, formatTime, nextActions, statusLabels } from '@/utils/presentation'
import { NO_ACK_SLA, ackSlaState, ackSlaTagType } from '@/utils/incident-sla'
import type { AlertPage, Incident, TimelinePage } from '@/types'
import type { IncidentPanel } from '@/router'

function lazyPanel<T extends Component>(loader: AsyncComponentLoader<T>): T {
  return defineAsyncComponent({
    loader,
    loadingComponent: () => h('p', { role: 'status', class: 'state-block' }, '正在加载面板…'),
    errorComponent: () => h('p', { role: 'alert', class: 'state-block' }, '面板加载失败，请刷新页面后重试。'),
  })
}

const DiagnosisPanel = lazyPanel(() => import('@/components/diagnosis/DiagnosisPanel.vue'))
const TicketPanel = lazyPanel(() => import('@/components/ticket/TicketPanel.vue'))
const PostmortemPanel = lazyPanel(() => import('@/components/postmortem/PostmortemPanel.vue'))
const IncidentTracePanel = lazyPanel(() => import('@/components/incident/IncidentTracePanel.vue'))
const IncidentBusinessPanel = lazyPanel(() => import('@/components/incident/IncidentBusinessPanel.vue'))
const IncidentRelationsPanel = lazyPanel(() => import('@/components/incident/IncidentRelationsPanel.vue'))
const IncidentSilencesPanel = lazyPanel(() => import('@/components/incident/IncidentSilencesPanel.vue'))

const props = defineProps<{
  incidentId: string
  authorization: string
  panel: IncidentPanel
  workOrderId?: string
}>()
const emit = defineEmits<{
  close: []
  updated: []
  expired: []
  openIncident: [id: string]
  selectPanel: [panel: IncidentPanel]
}>()
const dialog = ref<HTMLDialogElement>()
const incident = ref<Incident>()
const loading = ref(true)
const saving = ref(false)
const error = ref('')
const reason = ref('')
const tab = computed(() => props.panel)
const panels = [
  { id: 'timeline', label: '活动时间线' },
  { id: 'alerts', label: '关联告警' },
  { id: 'diagnosis', label: 'AI 诊断' },
  { id: 'evidence', label: '证据详情' },
  { id: 'tickets', label: '审批与工单' },
  { id: 'postmortems', label: '复盘与知识' },
  { id: 'relations', label: '关联事件' },
  { id: 'silences', label: '维护静默' },
  { id: 'business', label: '负责人 / 升级 / 备注' },
  { id: 'trace', label: '业务追踪' },
] as const satisfies readonly { id: IncidentPanel; label: string }[]
const relationsPanel = ref<InstanceType<typeof IncidentRelationsPanel>>()
const relationsOpened = ref(false)
const silencesPanel = ref<InstanceType<typeof IncidentSilencesPanel>>()
const success = ref('')
const action = computed(() => (incident.value ? nextActions[incident.value.status] : undefined))
const now = ref(Date.now())
let clock: number | undefined
const ackSla = computed(() =>
  incident.value ? ackSlaState(incident.value, now.value) : NO_ACK_SLA,
)
const ackSlaNote = computed(() => {
  const value = incident.value
  if (!value) return '—'
  if (value.status !== 'OPEN' || value.acknowledgedAt) return '已确认，不再计时'
  return '未设置 ACK 截止'
})
const controller = new AbortController()
const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
const api = createApi(props.authorization)
const base = '/incidents/' + encodeURIComponent(props.incidentId)

function createHistory<T>(resource: 'timeline' | 'alerts') {
  const data = shallowRef<T>()
  const loading = ref(false)
  const error = ref('')
  let request: AbortController | undefined
  let requestedPage = 1

  function reset(): void {
    request?.abort()
    request = undefined
    data.value = undefined
    loading.value = false
    error.value = ''
    requestedPage = 1
  }

  async function load(page = 1): Promise<void> {
    if (loading.value) return
    const current = new AbortController()
    request = current
    requestedPage = page
    loading.value = true
    error.value = ''
    try {
      const result = await api.request<T>(`${base}/${resource}?page=${page}&size=20`, {
        signal: current.signal,
      })
      if (!current.signal.aborted) data.value = result
    } catch (cause: unknown) {
      if (current.signal.aborted) return
      if (cause instanceof ApiError && cause.status === 401) emit('expired')
      else error.value = errorMessage(cause)
    } finally {
      if (request === current) {
        request = undefined
        loading.value = false
      }
    }
  }

  return { data, loading, error, load, reset, retry: () => load(requestedPage) }
}

const timelineHistory = createHistory<TimelinePage>('timeline')
const alertHistory = createHistory<AlertPage>('alerts')
const { data: timeline, loading: timelineLoading, error: timelineError, load: loadTimeline } = timelineHistory
const { data: alerts, loading: alertsLoading, error: alertsError, load: loadAlerts } = alertHistory

function loadActiveHistory(): void {
  if (tab.value === 'timeline' && !timeline.value) void loadTimeline()
  if (tab.value === 'alerts' && !alerts.value) void loadAlerts()
}

watch(tab, loadActiveHistory)

const severityTone = computed(() => {
  switch (incident.value?.severity) {
    case 'SEV1':
      return 'danger'
    case 'SEV2':
      return 'warning'
    case 'SEV3':
      return 'primary'
    default:
      return 'info'
  }
})
const statusTone = computed(() => {
  switch (incident.value?.status) {
    case 'RESOLVED':
    case 'CLOSED':
      return 'success'
    case 'MITIGATED':
      return 'primary'
    case 'INVESTIGATING':
    case 'ACKNOWLEDGED':
      return 'warning'
    default:
      return 'info'
  }
})
function reportError(cause: unknown): void {
  if (controller.signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) emit('expired')
  else error.value = errorMessage(cause)
}
async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  timelineHistory.reset()
  alertHistory.reset()
  loadActiveHistory()
  try {
    incident.value = await api.request<Incident>(base, { signal: controller.signal })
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
      base + '/transitions',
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
function ticketUpdated(): void {
  emit('updated')
  void load()
}
function refresh(): void {
  void load()
  void relationsPanel.value?.refresh()
  void silencesPanel.value?.refresh()
}
function selectTab(panel: IncidentPanel): void {
  if (panel === 'relations') relationsOpened.value = true
  emit('selectPanel', panel)
}
function onBackdrop(event: MouseEvent): void {
  if (event.target === dialog.value) emit('close')
}
onMounted(() => {
  dialog.value?.showModal()
  clock = window.setInterval(() => {
    now.value = Date.now()
  }, 1000)
  void load()
})
onUnmounted(() => {
  if (clock !== undefined) window.clearInterval(clock)
  controller.abort()
  timelineHistory.reset()
  alertHistory.reset()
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
      <header class="drawer-header incident-drawer-header">
        <h2 id="detail-title">事件详情</h2>
        <button type="button" class="close-button" aria-label="关闭详情" @click="emit('close')">
          ×
        </button>
      </header>
      <el-alert
        v-if="error"
        class="drawer-message"
        type="error"
        :closable="false"
        show-icon
      >
        <template #title>
          {{ error }}
          <el-button v-if="!incident" text type="primary" @click="load">重试</el-button>
        </template>
      </el-alert>
      <el-alert
        v-if="success"
        role="status"
        class="drawer-message"
        type="success"
        :title="success"
        :closable="false"
        show-icon
      />
      <div v-if="loading && !incident" class="state-block">
        <el-skeleton :rows="6" animated />
      </div>
      <template v-else-if="incident">
        <section class="detail-overview">
          <div class="detail-badges">
            <el-tag :type="severityTone" effect="plain" size="small">{{ incident.severity }}</el-tag>
            <el-tag :type="statusTone" effect="light" size="small">
              {{ statusLabels[incident.status] || incident.status }}
            </el-tag>
            <el-tag type="info" effect="plain" size="small">{{ incident.environment }}</el-tag>
          </div>
          <h3>{{ incident.title }}</h3>
          <p class="detail-id">{{ incident.incidentId }}</p>
          <dl class="incident-facts">
            <div><dt>所属服务</dt><dd>{{ incident.service }}</dd></div>
            <div><dt>责任人</dt><dd>{{ incident.assigneeId || '待分配' }}</dd></div>
            <div><dt>集群 / 命名空间</dt><dd>{{ incident.cluster }} / {{ incident.namespace || '—' }}</dd></div>
            <div><dt>关联告警</dt><dd>{{ incident.alertCount }} 条</dd></div>
            <div><dt>首次发生</dt><dd>{{ formatTime(incident.firstOccurredAt) }}</dd></div>
            <div><dt>最近观测</dt><dd>{{ formatTime(incident.lastObservedAt) }}</dd></div>
            <div>
              <dt>ACK SLA</dt>
              <dd>
                <el-tag v-if="ackSla.phase !== 'none'" :type="ackSlaTagType(ackSla.tone)" effect="light" size="small">{{ ackSla.label }}</el-tag>
                <span v-else>{{ ackSlaNote }}</span>
              </dd>
            </div>
            <div><dt>ACK 截止</dt><dd>{{ incident.ackDeadline ? formatTime(incident.ackDeadline) : '—' }}</dd></div>
          </dl>
        </section>
        <el-form v-if="action" class="action-panel" label-position="top" @submit.prevent="transition">
          <h3>下一步 · {{ actionLabels[action] }}</h3>
          <el-form-item label="处理说明">
            <el-input
              id="action-reason"
              v-model="reason"
              type="textarea"
              maxlength="1000"
              :rows="3"
              :placeholder="
                action === 'MARK_MITIGATED' ? '说明缓解措施、效果及剩余风险' : '记录认领或调查说明'
              "
            />
          </el-form-item>
          <div class="action-footer">
            <small>变更将记录至事件时间线</small>
            <el-button
              type="primary"
              native-type="submit"
              :disabled="saving || loading || !reason.trim()"
            >
              {{ saving ? '正在提交…' : actionLabels[action] }}
            </el-button>
          </div>
        </el-form>
        <div v-else class="detail-notice">
          {{
            incident.status === 'MITIGATED'
              ? '已记录缓解措施。完成恢复验证后，方可进入恢复与关闭流程。'
              : '当前状态无可执行的下一步操作。'
          }}
        </div>
        <section class="detail-history" aria-labelledby="incident-panels-title">
          <div class="detail-history-heading">
            <h3 id="incident-panels-title">处置记录与工具</h3>
            <el-button text type="primary" :disabled="loading" @click="refresh">刷新</el-button>
          </div>
          <nav class="detail-tabs" aria-label="事件详情面板">
            <button
              v-for="entry in panels"
              :key="entry.id"
              type="button"
              :aria-pressed="tab === entry.id"
              @click="selectTab(entry.id)"
            >
              {{ entry.label }}
              <span v-if="entry.id === 'timeline' && timeline" aria-hidden="true">{{ timeline.total }}</span>
              <span v-if="entry.id === 'alerts'" aria-hidden="true">{{ alerts?.total ?? incident.alertCount }}</span>
            </button>
          </nav>
          <IncidentBusinessPanel
            v-if="tab === 'business'"
            :incident="incident"
            :authorization="authorization"
            @expired="emit('expired')"
            @updated="ticketUpdated"
          />
          <IncidentTracePanel
            v-if="tab === 'trace'"
            :incident-id="incidentId"
            :authorization="authorization"
            @unauthorized="emit('expired')"
          />
          <template v-else-if="tab === 'timeline'">
            <el-alert v-if="timelineError" type="error" :closable="false" show-icon>
              <template #title>
                活动时间线加载失败：{{ timelineError }}
                <el-button text type="primary" @click="timelineHistory.retry()">重试</el-button>
              </template>
            </el-alert>
            <el-skeleton v-if="timelineLoading && !timeline" :rows="2" animated />
            <el-timeline v-else-if="timeline?.items.length" class="timeline">
              <el-timeline-item
                v-for="entry in timeline.items"
                :key="entry.id"
                :timestamp="formatTime(entry.occurredAt)"
                placement="top"
              >
                <div class="timeline-meta">
                  <strong>{{ entry.eventType }}</strong>
                </div>
                <p>{{ entry.summary }}</p>
                <small>{{ entry.actorId || '系统' }}</small>
              </el-timeline-item>
            </el-timeline>
            <el-empty v-else-if="timeline && !timelineError" description="暂无活动记录" :image-size="64" />
            <el-pagination
              v-if="timeline && timeline.total > timeline.size"
              class="detail-pager"
              layout="prev, pager, next"
              :current-page="timeline.page"
              :page-size="timeline.size"
              :total="timeline.total"
              :disabled="timelineLoading"
              @current-change="loadTimeline"
            />
          </template>
          <template v-else-if="tab === 'alerts'">
            <el-alert v-if="alertsError" type="error" :closable="false" show-icon>
              <template #title>
                关联告警加载失败：{{ alertsError }}
                <el-button text type="primary" @click="alertHistory.retry()">重试</el-button>
              </template>
            </el-alert>
            <el-skeleton v-if="alertsLoading && !alerts" :rows="2" animated />
            <el-space v-else-if="alerts?.items.length" direction="vertical" fill class="alert-list">
              <el-card v-for="alert in alerts.items" :key="alert.eventId" shadow="never">
                <div class="alert-head">
                  <strong>{{ alert.sourceEventId }}</strong>
                  <el-tag type="info" size="small" effect="plain">{{ alert.status }}</el-tag>
                </div>
                <p>{{ alert.instance || '未提供实例' }} <span>· {{ alert.severity }}</span></p>
                <small>{{ formatTime(alert.occurredAt) }}</small>
              </el-card>
            </el-space>
            <el-empty v-else-if="alerts && !alertsError" description="暂无关联告警" :image-size="64" />
            <el-pagination
              v-if="alerts && alerts.total > alerts.size"
              class="detail-pager"
              layout="prev, pager, next"
              :current-page="alerts.page"
              :page-size="alerts.size"
              :total="alerts.total"
              :disabled="alertsLoading"
              @current-change="loadAlerts"
            />
          </template>
          <TicketPanel
            v-if="tab === 'tickets'"
            :key="incidentId + authorization + (workOrderId ?? '')"
            :work-order-id="workOrderId"
            :incident="incident"
            :authorization="authorization"
            @expired="emit('expired')"
            @updated="ticketUpdated"
          />
          <PostmortemPanel
            v-if="tab === 'postmortems'"
            :key="incidentId + authorization"
            :incident="incident"
            :authorization="authorization"
            @expired="emit('expired')"
            @updated="ticketUpdated"
          />
          <DiagnosisPanel
            v-if="tab === 'diagnosis' || tab === 'evidence'"
            :evidence-only="tab === 'evidence'"
            :incident-id="incidentId"
            :authorization="authorization"
            @expired="emit('expired')"
          />
          <IncidentSilencesPanel
            v-if="tab === 'silences'"
            ref="silencesPanel"
            :incident-id="incidentId"
            :authorization="authorization"
            @expired="emit('expired')"
          />
          <IncidentRelationsPanel
            v-if="relationsOpened || tab === 'relations'"
            v-show="tab === 'relations'"
            ref="relationsPanel"
            :incident="incident"
            :authorization="authorization"
            @expired="emit('expired')"
            @changed="load"
            @open-incident="emit('openIncident', $event)"
          />
        </section>
      </template>
    </div>
  </dialog>
</template>

<style scoped>
.state-block {
  padding: 16px 0;
}
.detail-badges {
  margin-bottom: 8px;
}
.action-panel {
  display: grid;
  gap: 4px;
}
.action-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.alert-list {
  width: 100%;
}
.alert-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.timeline-meta {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.detail-pager {
  margin-top: 12px;
  justify-content: flex-start;
}
</style>
