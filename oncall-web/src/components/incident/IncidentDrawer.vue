<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { actionLabels, formatTime, nextActions, statusLabels } from '@/utils/presentation'
import type { Alert, Incident, TimelineEntry } from '@/types'
import type { IncidentPanel } from '@/router'
import DiagnosisPanel from '@/components/diagnosis/DiagnosisPanel.vue'
import TicketPanel from '@/components/ticket/TicketPanel.vue'
import PostmortemPanel from '@/components/postmortem/PostmortemPanel.vue'
import IncidentTracePanel from '@/components/incident/IncidentTracePanel.vue'
import IncidentBusinessPanel from '@/components/incident/IncidentBusinessPanel.vue'
import IncidentRelationsPanel from '@/components/incident/IncidentRelationsPanel.vue'
import IncidentSilencesPanel from '@/components/incident/IncidentSilencesPanel.vue'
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
const timeline = ref<TimelineEntry[]>([])
const alerts = ref<Alert[]>([])
const loading = ref(true)
const saving = ref(false)
const error = ref('')
const reason = ref('')
const tab = computed(() => props.panel)
const relationsPanel = ref<InstanceType<typeof IncidentRelationsPanel>>()
const relationsOpened = ref(false)
const silencesPanel = ref<InstanceType<typeof IncidentSilencesPanel>>()
const success = ref('')
const action = computed(() => (incident.value ? nextActions[incident.value.status] : undefined))
const controller = new AbortController()
const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
const api = createApi(props.authorization)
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
function ticketUpdated(): void {
  emit('updated')
  void load()
}
function refresh(): void {
  void load()
  void relationsPanel.value?.refresh()
  void silencesPanel.value?.refresh()
}
function openRelations(): void {
  relationsOpened.value = true
  emit('selectPanel', 'relations')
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
        <el-button class="close-button" aria-label="关闭详情" text @click="emit('close')">
          ×
        </el-button>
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
          <el-space wrap size="small" class="detail-badges">
            <el-tag :type="severityTone" effect="dark" size="small">{{ incident.severity }}</el-tag>
            <el-tag :type="statusTone" effect="light" size="small">
              {{ statusLabels[incident.status] || incident.status }}
            </el-tag>
            <el-tag type="info" effect="plain" size="small">{{ incident.environment }}</el-tag>
          </el-space>
          <h3>{{ incident.title }}</h3>
          <p class="detail-id">{{ incident.incidentId }}</p>
          <el-descriptions class="detail-grid" :column="2" size="small" border>
            <el-descriptions-item label="所属服务">{{ incident.service }}</el-descriptions-item>
            <el-descriptions-item label="责任人">
              {{ incident.assigneeId || '待分配' }}
            </el-descriptions-item>
            <el-descriptions-item label="集群 / 命名空间">
              {{ incident.cluster }} / {{ incident.namespace || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="关联告警">
              {{ incident.alertCount }} 条
            </el-descriptions-item>
            <el-descriptions-item label="首次发生">
              {{ formatTime(incident.firstOccurredAt) }}
            </el-descriptions-item>
            <el-descriptions-item label="最近观测">
              {{ formatTime(incident.lastObservedAt) }}
            </el-descriptions-item>
          </el-descriptions>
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
        <section class="detail-history">
          <div class="detail-tabs">
            <el-button
              :class="{ active: tab === 'timeline' }"
              :aria-pressed="tab === 'timeline'"
              @click="emit('selectPanel', 'timeline')"
            >
              活动时间线 <span>{{ timeline.length }}</span>
            </el-button>
            <el-button
              :class="{ active: tab === 'alerts' }"
              :aria-pressed="tab === 'alerts'"
              @click="emit('selectPanel', 'alerts')"
            >
              关联告警 <span>{{ alerts.length }}</span>
            </el-button>
            <el-button
              :class="{ active: tab === 'diagnosis' }"
              :aria-pressed="tab === 'diagnosis'"
              @click="emit('selectPanel', 'diagnosis')"
            >
              AI 诊断
            </el-button>
            <el-button
              :class="{ active: tab === 'evidence' }"
              :aria-pressed="tab === 'evidence'"
              @click="emit('selectPanel', 'evidence')"
            >
              证据详情
            </el-button>
            <el-button
              :class="{ active: tab === 'tickets' }"
              :aria-pressed="tab === 'tickets'"
              @click="emit('selectPanel', 'tickets')"
            >
              审批与工单
            </el-button>
            <el-button
              :class="{ active: tab === 'postmortems' }"
              :aria-pressed="tab === 'postmortems'"
              @click="emit('selectPanel', 'postmortems')"
            >
              复盘与知识
            </el-button>
            <el-button
              :class="{ active: tab === 'relations' }"
              :aria-pressed="tab === 'relations'"
              @click="openRelations"
            >
              关联事件
            </el-button>
            <el-button
              :class="{ active: tab === 'silences' }"
              :aria-pressed="tab === 'silences'"
              @click="emit('selectPanel', 'silences')"
            >
              维护静默
            </el-button>
            <el-button text type="primary" :disabled="loading" @click="refresh">刷新</el-button>
          </div>
          <el-button
            text
            type="primary"
            :aria-pressed="tab === 'business'"
            @click="emit('selectPanel', 'business')"
          >
            负责人 / 升级 / 备注
          </el-button>
          <IncidentBusinessPanel
            v-if="tab === 'business'"
            :incident="incident"
            :authorization="authorization"
            @expired="emit('expired')"
            @updated="ticketUpdated"
          />
          <el-button
            text
            type="primary"
            :aria-pressed="tab === 'trace'"
            @click="emit('selectPanel', 'trace')"
          >
            业务追踪
          </el-button>
          <IncidentTracePanel
            v-if="tab === 'trace'"
            :incident-id="incidentId"
            :authorization="authorization"
            @unauthorized="emit('expired')"
          />
          <template v-else-if="tab === 'timeline'">
            <el-timeline v-if="timeline.length" class="timeline">
              <el-timeline-item
                v-for="entry in timeline"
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
            <el-empty v-else description="暂无活动记录" :image-size="64" />
          </template>
          <template v-else-if="tab === 'alerts'">
            <el-space v-if="alerts.length" direction="vertical" fill class="alert-list">
              <el-card v-for="alert in alerts" :key="alert.eventId" shadow="never">
                <div class="alert-head">
                  <strong>{{ alert.sourceEventId }}</strong>
                  <el-tag type="info" size="small" effect="plain">{{ alert.status }}</el-tag>
                </div>
                <p>{{ alert.instance || '未提供实例' }} <span>· {{ alert.severity }}</span></p>
                <small>{{ formatTime(alert.occurredAt) }}</small>
              </el-card>
            </el-space>
            <el-empty v-else description="暂无关联告警" :image-size="64" />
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
.detail-grid {
  margin: 12px 0 16px;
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
</style>
