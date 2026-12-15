<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { formatTime } from '@/utils/presentation'
import { ticketStatusLabel } from '@/api/tickets'
import { emptyIncidentFilters, routePath } from '@/router'

interface Order {
  workOrderId: string
  incidentId: string
  orderNo: string
  title: string
  service: string
  environment: string
  status: string
  assigneeId: string
  createdAt: string
}
const props = defineProps<{
  authorization: string
  mine: boolean
  service?: string
  environment?: string
}>()
const emit = defineEmits<{ unauthorized: [] }>()
const statuses = ['CREATED', 'ASSIGNED', 'IN_PROGRESS', 'WAITING_VERIFY', 'RESOLVED', 'CLOSED']
const orderStatus = ref('')
const mine = ref(props.mine)
const pageSize = 20
const page = ref(1)
const total = ref(0)
const rows = ref<Order[]>([])
const loading = ref(true)
const error = ref('')
let pending: AbortController | undefined

async function load(next = 1) {
  pending?.abort()
  const request = new AbortController()
  pending = request
  loading.value = true
  error.value = ''
  rows.value = []
  const query = new URLSearchParams({
    page: String(next),
    size: String(pageSize),
    mine: String(mine.value),
  })
  if (orderStatus.value) query.set('status', orderStatus.value)
  if (props.service) query.set('service', props.service)
  if (props.environment) query.set('environment', props.environment)
  try {
    const result = await createApi(props.authorization).request<{ items: Order[]; total: number }>(
      '/work-orders/queue?' + query,
      { signal: request.signal },
    )
    if (request.signal.aborted) return
    rows.value = result.items
    page.value = next
    total.value = result.total
  } catch (cause) {
    if (request.signal.aborted) return
    total.value = 0
    if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
    else error.value = errorMessage(cause)
  } finally {
    if (!request.signal.aborted) loading.value = false
  }
}
function detail(order: Order) {
  return routePath({
    kind: 'incidents',
    id: order.incidentId,
    panel: 'tickets',
    workOrderId: order.workOrderId,
    filters: emptyIncidentFilters,
  })
}
onMounted(() => void load())
onUnmounted(() => pending?.abort())
</script>

<template>
  <main class="content">
    <header class="page-heading">
      <div>
        <h1>工单列表</h1>
        <p>查看当前账户有权访问的工单。</p>
      </div>
    </header>
    <el-form class="filters" label-position="top" @submit.prevent="load()">
      <el-form-item label="工单状态">
        <el-select v-model="orderStatus" aria-label="工单状态" placeholder="全部状态">
          <el-option label="全部状态" value="" />
          <el-option
            v-for="status in statuses"
            :key="status"
            :label="ticketStatusLabel(status)"
            :value="status"
          />
        </el-select>
      </el-form-item>
      <el-form-item class="mine">
        <el-checkbox v-model="mine">仅我负责</el-checkbox>
      </el-form-item>
      <el-button native-type="submit" :disabled="loading">筛选工单</el-button>
    </el-form>
    <p v-if="props.service || props.environment">
      范围 {{ props.service || '全部服务' }} / {{ props.environment || '全部环境' }}
    </p>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon role="alert" />
    <template v-else-if="loading">
      <p role="status">正在读取工单…</p>
      <el-skeleton :rows="3" animated />
    </template>
    <el-empty v-else-if="!rows.length" description="当前筛选范围内没有工单。" :image-size="64" />
    <div v-else class="table-scroll incident-panel">
      <el-table :data="rows" row-key="workOrderId">
        <el-table-column label="工单" min-width="220">
          <template #default="{ row }">
            <a class="incident-link" :href="detail(row as Order)">{{ row.title }}</a
            ><small class="cell-subline">{{ row.orderNo }}</small>
          </template>
        </el-table-column>
        <el-table-column label="状态" min-width="120">
          <template #default="{ row }">{{ ticketStatusLabel(row.status) }}</template>
        </el-table-column>
        <el-table-column label="服务 / 环境" min-width="160">
          <template #default="{ row }">{{ row.service }} / {{ row.environment }}</template>
        </el-table-column>
        <el-table-column label="负责人" min-width="120">
          <template #default="{ row }">{{ row.assigneeId || '未分配' }}</template>
        </el-table-column>
        <el-table-column label="创建时间" min-width="160">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
    </div>
    <footer v-if="!error && total" class="table-footer">
      <span>{{ total }} 条工单</span>
      <el-pagination
        layout="prev, pager, next"
        :total="total"
        :page-size="pageSize"
        :current-page="page"
        :disabled="loading"
        @current-change="load"
      />
    </footer>
  </main>
</template>

<style scoped>
.filters .mine {
  display: flex;
  flex-direction: row;
  align-items: center;
}
.table-scroll {
  overflow-x: auto;
}
</style>
