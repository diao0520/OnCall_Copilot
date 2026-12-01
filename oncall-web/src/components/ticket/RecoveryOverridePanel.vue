<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { formatTime } from '@/utils/presentation'
import { createTicketCommand, ticketStatusLabel } from '@/api/tickets'
import type { TicketCommand, WorkOrder } from '@/api/tickets'
import type { Incident } from '@/types'

interface Override {
  id: string
  requester: string
  reviewer: string | null
  status: string
  reason: string
  risk: string
  incompleteChecks: string
  reviewReason: string | null
  expiresAt: string
  customerImpact: string
  resolvedAt: string
  canDecide: boolean
}
const props = defineProps<{
  incident: Incident
  order: WorkOrder
  authorization: string
  canExecute: boolean
}>()
const emit = defineEmits<{ updated: []; denied: [cause: ApiError] }>()
const open = ref(false)
const busy = ref(false)
const loading = ref(false)
const error = ref('')
const requests = ref<Override[]>([])
const form = ref({ reason: '', risk: '', incompleteChecks: '', customerImpact: '', resolvedAt: '' })
const decisionReasons = ref<Record<string, string>>({})
const controller = new AbortController()
const path = computed(
  () => '/work-orders/' + encodeURIComponent(props.order.workOrderId) + '/recovery-overrides',
)
const canRequest = computed(
  () =>
    props.canExecute &&
    props.order.status === 'WAITING_VERIFY' &&
    props.incident.status === 'MITIGATED' &&
    !requests.value.some((row) => row.status === 'PENDING'),
)
let previous: { fingerprint: string; command: TicketCommand<Override> } | undefined

function handle(cause: unknown) {
  if (controller.signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) emit('denied', cause)
  else error.value = errorMessage(cause)
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    requests.value = await createApi(props.authorization).request<Override[]>(path.value, {
      signal: controller.signal,
    })
  } catch (cause) {
    handle(cause)
  } finally {
    loading.value = false
  }
}

async function send(endpoint: string, payload: unknown) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  const fingerprint = endpoint + JSON.stringify(payload)
  if (previous?.fingerprint !== fingerprint)
    previous = { fingerprint, command: createTicketCommand(props.authorization, endpoint, payload) }
  try {
    const saved = await previous.command.send(controller.signal)
    previous = undefined
    await load()
    if (saved.status === 'APPROVED' && !controller.signal.aborted) emit('updated')
  } catch (cause) {
    handle(cause)
  } finally {
    busy.value = false
  }
}

async function submit() {
  const date = new Date(form.value.resolvedAt)
  if (!Number.isFinite(date.getTime())) {
    error.value = '请填写人工确认的恢复时间'
    return
  }
  await send(path.value, {
    ...form.value,
    resolvedAt: date.toISOString(),
    expectedOrderVersion: props.order.version,
    expectedIncidentVersion: props.incident.version,
  })
}

onUnmounted(() => controller.abort())
watch(open, (expanded) => {
  if (expanded) void load()
})
</script>

<template>
  <section class="override" aria-label="人工例外关闭">
    <el-button text type="primary" :aria-expanded="open" @click="open = !open">
      人工例外关闭
    </el-button>
    <div v-if="open">
      <el-alert
        class="override-hint"
        type="info"
        :closable="false"
        show-icon
        title="由另一位有审批权限的人员核准。系统保留原恢复验证结果。"
      />
      <el-alert
        v-if="error"
        class="override-alert"
        type="error"
        :title="error"
        :closable="false"
        show-icon
      />
      <el-space class="override-toolbar">
        <el-button :disabled="loading || busy" @click="load">刷新例外审批</el-button>
      </el-space>
      <div v-if="loading" class="state-block"><el-skeleton :rows="4" animated /></div>
      <el-empty v-else-if="!requests.length" description="暂无例外关闭申请" :image-size="64" />
      <el-space v-else direction="vertical" fill size="small" class="override-list">
        <el-card v-for="row in requests" :key="row.id" shadow="never">
          <template #header>
            <el-space wrap size="small">
              <el-tag type="warning" effect="light">{{ ticketStatusLabel(row.status) }}</el-tag>
              <span class="requester">{{ row.requester }}</span>
            </el-space>
          </template>
          <el-descriptions :column="1" size="small" border>
            <el-descriptions-item label="理由">{{ row.reason }}</el-descriptions-item>
            <el-descriptions-item label="风险及缓解措施">{{ row.risk }}</el-descriptions-item>
            <el-descriptions-item label="未完成检查">{{ row.incompleteChecks }}</el-descriptions-item>
            <el-descriptions-item label="客户影响">{{ row.customerImpact }}</el-descriptions-item>
            <el-descriptions-item label="人工确认恢复时间">
              {{ formatTime(row.resolvedAt) }}
            </el-descriptions-item>
            <el-descriptions-item label="审批截止">
              {{ formatTime(row.expiresAt) }}
            </el-descriptions-item>
            <template v-if="row.reviewer">
              <el-descriptions-item label="审批人">{{ row.reviewer }}</el-descriptions-item>
              <el-descriptions-item label="审批意见">{{ row.reviewReason }}</el-descriptions-item>
            </template>
          </el-descriptions>
          <div v-if="row.canDecide" class="decision-block">
            <el-input
              v-model="decisionReasons[row.id]"
              type="textarea"
              :rows="2"
              maxlength="1500"
              show-word-limit
              placeholder="审批意见"
            />
            <el-space class="decision-actions">
              <el-button
                v-for="decision in ['APPROVE', 'REJECT']"
                :key="decision"
                :type="decision === 'APPROVE' ? 'danger' : 'default'"
                :disabled="busy || !decisionReasons[row.id]?.trim()"
                @click="
                  send(path + '/' + row.id + '/decisions', {
                    decision,
                    reason: decisionReasons[row.id],
                  })
                "
              >
                {{ decision === 'APPROVE' ? '批准并关闭工单和事件' : '驳回' }}
              </el-button>
            </el-space>
          </div>
        </el-card>
      </el-space>
      <el-form v-if="!loading && canRequest" label-position="top" class="override-form">
        <el-form-item label="申请理由">
          <el-input v-model.trim="form.reason" type="textarea" :rows="2" maxlength="1500" />
        </el-form-item>
        <el-form-item label="风险及缓解措施">
          <el-input v-model.trim="form.risk" type="textarea" :rows="2" maxlength="1500" />
        </el-form-item>
        <el-form-item label="未完成检查">
          <el-input v-model.trim="form.incompleteChecks" type="textarea" :rows="2" maxlength="1500" />
        </el-form-item>
        <el-form-item label="客户影响">
          <el-input v-model.trim="form.customerImpact" type="textarea" :rows="2" maxlength="1500" />
        </el-form-item>
        <el-form-item label="人工确认恢复时间">
          <el-date-picker
            v-model="form.resolvedAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="选择恢复时间"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :disabled="busy" @click="submit">提交例外关闭申请</el-button>
        </el-form-item>
      </el-form>
    </div>
  </section>
</template>

<style scoped>
.override {
  margin-block: 14px;
}
.override-hint {
  margin-bottom: 10px;
}
.override-alert {
  margin-bottom: 10px;
}
.override-toolbar {
  margin-bottom: 10px;
}
.state-block {
  padding: 8px 0;
}
.override-list {
  width: 100%;
}
.requester {
  font-weight: 600;
}
.decision-block {
  display: grid;
  gap: 8px;
  margin-top: 12px;
}
.decision-actions {
  flex-wrap: wrap;
}
.override-form {
  margin-top: 16px;
}
</style>
