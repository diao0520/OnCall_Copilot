<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { formatTime } from '@/utils/presentation'

type Queue = 'outbox' | 'ticket-outbox' | 'notifications' | 'dlq'
interface Row {
  id?: string
  eventId?: string
  incidentId?: string
  messageKey?: string
  consumerGroup?: string
  status?: string
  attempts?: number
  nextAttemptAt?: string
  lastError?: string
  reason?: string
}
const props = defineProps<{ authorization: string }>()
const emit = defineEmits<{ unauthorized: [] }>()
const queues: Record<Queue, string> = {
  outbox: '告警 Outbox',
  'ticket-outbox': '工单 Outbox',
  notifications: '通知任务',
  dlq: '隔离记录',
}
const queueKeys = Object.keys(queues) as Queue[]
const selected = ref<Queue>('outbox')
const items = ref<Row[]>([])
const filter = ref('')
const error = ref('')
const notice = ref('')
const loading = ref(true)
const saving = ref(false)
const target = ref<Row>()
const reason = ref('')
const api = createApi(props.authorization)
const lifetime = new AbortController()
let request: AbortController | undefined
const rows = computed(() => {
  const query = filter.value.trim().toLowerCase()
  return items.value.filter(
    (row) =>
      [row.id, row.eventId, row.incidentId, row.messageKey].some((value) =>
        value?.toLowerCase().includes(query),
      ) || !query,
  )
})
const waiting = computed(
  () =>
    items.value.filter((row) =>
      ['NEW', 'PENDING', 'PUBLISHING', 'SENDING'].includes(row.status ?? ''),
    ).length,
)
const dead = computed(() => items.value.filter((row) => row.status === 'DLQ').length)
const previewTitle = computed(() =>
  selected.value === 'notifications' ? '预览通知重试' : '预览消息重放',
)
function preview(row: Row) {
  target.value = row
  reason.value = ''
}
function identify(row: Row) {
  return row.eventId ?? row.id ?? ''
}
function handle(cause: unknown) {
  if (lifetime.signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
  else error.value = errorMessage(cause)
}
async function load(queue = selected.value) {
  request?.abort()
  const current = new AbortController()
  request = current
  selected.value = queue
  loading.value = true
  error.value = ''
  items.value = []
  target.value = undefined
  reason.value = ''
  try {
    const data = await api.request<Row[]>('/admin/' + queue, { signal: current.signal })
    if (!current.signal.aborted) items.value = data
  } catch (cause) {
    if (!current.signal.aborted) handle(cause)
  } finally {
    if (!current.signal.aborted) loading.value = false
  }
}
async function replay() {
  const row = target.value
  if (!row || saving.value || !reason.value.trim()) return
  const queue = selected.value
  const id = queue === 'ticket-outbox' ? row.eventId : row.id
  if (!id || row.status !== 'DLQ' || queue === 'dlq') return
  const action = queue === 'notifications' ? 'retry' : 'replay'
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await api.request('/admin/' + queue + '/' + encodeURIComponent(id) + '/' + action, {
      method: 'POST',
      body: JSON.stringify({ reason: reason.value.trim() }),
      signal: lifetime.signal,
    })
    if (lifetime.signal.aborted) return
    notice.value = action === 'retry' ? '通知重试已安排' : '消息重放已安排'
    await load(queue)
  } catch (cause) {
    handle(cause)
  } finally {
    saving.value = false
  }
}
onMounted(() => void load())
onUnmounted(() => {
  lifetime.abort()
  request?.abort()
})
</script>

<template>
  <main class="content">
    <section class="page-heading">
      <div>
        <h1>消息可靠性</h1>
        <p>查看最近记录、失败原因和下次尝试时间。</p>
      </div>
      <el-button :disabled="loading || saving" @click="load()">刷新记录</el-button>
    </section>
    <section class="incident-panel reliability">
      <el-radio-group
        v-model="selected"
        aria-label="可靠性记录类别"
        :disabled="saving"
        @change="load(selected)"
      >
        <el-radio-button v-for="queue in queueKeys" :key="queue" :value="queue">
          {{ queues[queue] }}
        </el-radio-button>
      </el-radio-group>
      <el-alert v-if="notice" role="status" type="success" :title="notice" :closable="false" show-icon />
      <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
      <div v-if="loading" class="state-block">
        <el-skeleton :rows="4" animated />
        <p>正在读取记录…</p>
      </div>
      <template v-if="!loading && !error">
        <p v-if="selected === 'dlq'">
          这里只显示应用隔离摘要。Broker 死信请在 RocketMQ 运维工具中查看。
        </p>
        <p v-else>
          最近 {{ items.length }} 条中，待发或处理中 {{ waiting }} 条，死信 {{ dead }} 条。
        </p>
        <el-form label-position="top" class="filter-form" @submit.prevent>
          <el-form-item label="按 Incident 或事件 ID 筛选">
            <el-input v-model="filter" maxlength="120" clearable />
          </el-form-item>
        </el-form>
        <el-empty v-if="!rows.length" description="当前没有匹配记录" :image-size="72" />
        <div v-else class="table-scroll">
          <el-table :data="rows" :row-key="identify" size="small">
            <el-table-column label="事件或任务 ID" min-width="180">
              <template #default="{ row }">{{ identify(row) }}</template>
            </el-table-column>
            <el-table-column label="Incident / 消费组" min-width="180">
              <template #default="{ row }">{{ row.incidentId || row.consumerGroup || '—' }}</template>
            </el-table-column>
            <el-table-column label="状态" min-width="110">
              <template #default="{ row }">{{ row.status || '已隔离' }}</template>
            </el-table-column>
            <el-table-column label="重试次数" width="100" align="right">
              <template #default="{ row }">{{ row.attempts ?? '—' }}</template>
            </el-table-column>
            <el-table-column label="下次尝试" min-width="140">
              <template #default="{ row }">
                {{ row.nextAttemptAt ? formatTime(row.nextAttemptAt) : '—' }}
              </template>
            </el-table-column>
            <el-table-column label="错误摘要" min-width="220">
              <template #default="{ row }">{{ row.lastError || row.reason || '—' }}</template>
            </el-table-column>
            <el-table-column label="操作" width="180">
              <template #default="{ row }">
                <el-button
                  v-if="row.status === 'DLQ' && selected !== 'dlq'"
                  text
                  type="primary"
                  :disabled="saving"
                  @click="preview(row)"
                >
                  处理 {{ identify(row) }}
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </template>
      <el-card v-if="target" class="action-panel" shadow="never">
        <template #header>
          <h2>{{ previewTitle }}</h2>
        </template>
        <p>{{ queues[selected] }} · {{ identify(target) }} · {{ target.status }}</p>
        <p v-if="target.incidentId">Incident {{ target.incidentId }}</p>
        <p>仅管理员可提交。重放可能产生重复投递，消息消费者应按事件 ID 去重。</p>
        <el-form label-position="top" @submit.prevent="replay">
          <el-form-item label="处理原因">
            <el-input v-model="reason" type="textarea" :rows="2" maxlength="1500" />
          </el-form-item>
          <el-space>
            <el-button :disabled="saving" @click="target = undefined">取消</el-button>
            <el-button
              type="primary"
              native-type="submit"
              :disabled="saving || !reason.trim()"
              :loading="saving"
            >
              确认提交
            </el-button>
          </el-space>
        </el-form>
      </el-card>
    </section>
  </main>
</template>

<style scoped>
.reliability {
  display: grid;
  gap: 12px;
  padding: 20px;
}
.reliability .action-panel {
  margin: 0;
}
.filter-form {
  max-width: 360px;
}
.state-block {
  display: grid;
  gap: 8px;
}
.table-scroll {
  overflow-x: auto;
}
</style>
