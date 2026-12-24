<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { createTicketCommand } from '@/api/tickets'
import type { TicketCommand } from '@/api/tickets'
import type { Incident } from '@/types'
import { strongerSeverities } from '@/utils/management'
import type { Identity } from '@/utils/management'
import { formatTime } from '@/utils/presentation'
const props = defineProps<{ incident: Incident; authorization: string }>()
const emit = defineEmits<{ updated: []; expired: [] }>()
interface Note {
  noteId: string
  body: string
  actorId: string
  createdAt: string
  correctionOf?: string
  reason?: string
}
interface NotePage {
  items: Note[]
  total: number
  page: number
  size: number
}
const api = createApi(props.authorization),
  lifetime = new AbortController()
const page = ref<NotePage>({ items: [], total: 0, page: 1, size: 20 })
const owner = ref<{ ownerId: string | null; ownerTeam: string | null; severitySource: string }>()
const loading = ref(false),
  saving = ref(false),
  error = ref(''),
  notice = ref('')
const identity = ref<Identity>()
const canNote = computed(() => identity.value?.permissions?.includes('note:write') ?? false)
const canEscalate = computed(() => identity.value?.permissions?.includes('incident:write') ?? false)
const body = ref(''),
  correctionOf = ref(''),
  correctionReason = ref(''),
  severity = ref(''),
  reason = ref('')
const severities = computed(() => strongerSeverities(props.incident.severity))
const commands = new Map<string, TicketCommand<unknown>>()
function failed(cause: unknown) {
  if (lifetime.signal.aborted) return
  if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) {
    page.value = { items: [], total: 0, page: 1, size: 20 }
    owner.value = undefined
    identity.value = undefined
    if (cause.status === 401) emit('expired')
  }
  error.value = errorMessage(cause)
}
async function load(next = page.value.page) {
  loading.value = true
  error.value = ''
  try {
    const base = '/incidents/' + encodeURIComponent(props.incident.incidentId)
    const result = await Promise.all([
      api.request<NotePage>(base + '/notes?page=' + next + '&size=20', { signal: lifetime.signal }),
      api.request<typeof owner.value>(base + '/owner', { signal: lifetime.signal }),
      api.request<Identity>('/auth/me', { signal: lifetime.signal }),
    ])
    if (lifetime.signal.aborted) return
    page.value = result[0]
    owner.value = result[1]
    identity.value = result[2]
  } catch (cause) {
    failed(cause)
  } finally {
    loading.value = false
  }
}
async function send(path: string, payload: unknown) {
  if (saving.value) return false
  saving.value = true
  error.value = ''
  notice.value = ''
  const identity = path + JSON.stringify(payload)
  let command = commands.get(identity)
  if (!command) {
    command = createTicketCommand(props.authorization, path, payload)
    commands.set(identity, command)
  }
  try {
    await command.send(lifetime.signal)
    if (lifetime.signal.aborted) return false
    commands.delete(identity)
    emit('updated')
    return true
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 409) {
      emit('updated')
      error.value = path.endsWith('/escalations')
        ? '事件已更新，请刷新后重新确认升级。'
        : errorMessage(cause)
    } else failed(cause)
    return false
  } finally {
    saving.value = false
  }
}
async function addNote() {
  if (!canNote.value || !body.value.trim()) return
  const saved = await send(
    '/incidents/' + encodeURIComponent(props.incident.incidentId) + '/notes',
    {
      body: body.value.trim(),
      correctionOf: correctionOf.value || null,
      reason: correctionOf.value ? correctionReason.value.trim() : null,
    },
  )
  if (saved) {
    body.value = ''
    correctionOf.value = ''
    correctionReason.value = ''
    notice.value = '备注已保存，原始记录继续保留。'
    await load(1)
  }
}
async function escalate() {
  if (!canEscalate.value || !severities.value.includes(severity.value) || !reason.value.trim())
    return
  if (
    await send('/incidents/' + encodeURIComponent(props.incident.incidentId) + '/escalations', {
      severity: severity.value,
      reason: reason.value.trim(),
      expectedVersion: props.incident.version,
    })
  ) {
    severity.value = ''
    reason.value = ''
    notice.value = '事件已升级，通知已加入发送队列。'
    await load()
  }
}
function correct(note: Note) {
  correctionOf.value = note.noteId
  body.value = note.body
  correctionReason.value = ''
}
function cancelCorrection() {
  correctionOf.value = ''
  body.value = ''
  correctionReason.value = ''
}
onMounted(() => void load())
onUnmounted(() => {
  lifetime.abort()
  commands.clear()
})
</script>
<template>
  <section class="business-panel" :aria-busy="loading">
    <h3>负责人、升级与独立备注</h3>
    <el-alert
      v-if="error"
      class="panel-message"
      type="error"
      :title="error"
      :closable="false"
      show-icon
    />
    <el-alert
v-if="notice"
      role="status"
      class="panel-message"
      type="success"
      :title="notice"
      :closable="false"
      show-icon
    />
    <p v-if="owner">
      Owner：{{ owner.ownerId || '未配置' }} · 团队：{{ owner.ownerTeam || '未配置' }} ·
      严重程度来源：{{ owner.severitySource }}
    </p>
    <p v-if="incident.ackDeadline || incident.escalationLevel" class="ack-escalation">
      ACK 超时升级：{{ incident.escalationLevel ? `已自动升级第 ${incident.escalationLevel} 级` : '未触发' }} ·
      截止时间：{{ incident.ackDeadline ? formatTime(incident.ackDeadline) : '—' }} ·
      最近升级：{{ incident.lastEscalatedAt ? formatTime(incident.lastEscalatedAt) : '—' }}
    </p>
    <el-form
      v-if="canEscalate && incident.status !== 'CLOSED' && severities.length"
      class="panel-form"
      label-position="top"
      @submit.prevent="escalate"
    >
      <h4>手动升级</h4>
      <el-form-item label="目标严重程度">
        <el-select v-model="severity" placeholder="请选择更高等级">
          <el-option v-for="sev in severities" :key="sev" :label="sev" :value="sev" />
        </el-select>
      </el-form-item>
      <el-form-item label="升级原因">
        <el-input v-model="reason" type="textarea" maxlength="1500" :rows="2" />
      </el-form-item>
      <el-button
        type="primary"
        native-type="submit"
        :disabled="saving || loading || !severity || !reason.trim()"
      >
        升级并通知
      </el-button>
    </el-form>
    <el-form v-if="canNote" class="panel-form" label-position="top" @submit.prevent="addNote">
      <h4>{{ correctionOf ? '追加更正备注' : '添加独立备注' }}</h4>
      <p v-if="correctionOf">更正原记录 {{ correctionOf }}；原文仍保留。</p>
      <el-form-item label="备注正文">
        <el-input v-model="body" type="textarea" maxlength="8000" :rows="4" />
      </el-form-item>
      <el-form-item v-if="correctionOf" label="更正原因">
        <el-input v-model="correctionReason" type="textarea" maxlength="1500" :rows="2" />
      </el-form-item>
      <el-space>
        <el-button type="primary" native-type="submit" :disabled="saving || loading || !body.trim()">
          保存备注
        </el-button>
        <el-button v-if="correctionOf" @click="cancelCorrection">取消更正</el-button>
      </el-space>
    </el-form>
    <header>
      <h4>备注历史（{{ page.total }}）</h4>
      <el-button :disabled="loading || saving" @click="load()">刷新备注</el-button>
    </header>
    <div v-if="loading" class="state-block"><el-skeleton :rows="3" animated /></div>
    <el-empty v-else-if="!page.items.length" description="暂无独立备注" :image-size="64" />
    <article v-for="note in page.items" :key="note.noteId">
      <p class="preserve">{{ note.body }}</p>
      <p v-if="note.correctionOf" class="muted">更正 {{ note.correctionOf }}：{{ note.reason }}</p>
      <small>{{ note.actorId }} · {{ formatTime(note.createdAt) }}</small
      ><el-button v-if="canNote" text type="primary" :disabled="saving" @click="correct(note)">
        追加更正
      </el-button>
    </article>
    <footer v-if="page.total > page.size">
      <el-pagination
        layout="prev, pager, next"
        :total="page.total"
        :page-size="page.size"
        :current-page="page.page"
        :disabled="loading"
        @current-change="load"
      />
    </footer>
  </section>
</template>
<style scoped>
.business-panel {
  padding: 20px 0;
  font-size: 13px;
  overflow-wrap: anywhere;
}
.panel-form {
  display: grid;
  gap: 4px;
  padding: 16px;
  border: 1px solid var(--ui-line);
  background: var(--ui-fill);
  border-radius: 8px;
  margin: 16px 0;
}
.panel-message {
  margin-bottom: 12px;
}
.state-block {
  padding: 8px 0;
}
.business-panel article {
  padding: 14px 0;
  border-bottom: 1px solid var(--ui-line);
}
.business-panel header,
.business-panel footer {
  display: flex;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
}
.business-panel footer {
  margin-top: 16px;
  justify-content: center;
}
.preserve {
  white-space: pre-wrap;
  line-height: 1.7;
}
small,
.muted {
  color: var(--ui-muted);
}
</style>
