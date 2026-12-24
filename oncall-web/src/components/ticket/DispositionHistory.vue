<script setup lang="ts">
import { onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { formatTime } from '@/utils/presentation'
const props = defineProps<{ workOrderId: string; authorization: string }>()
const emit = defineEmits<{ denied: [cause: ApiError] }>()
interface Disposition {
  dispositionId: string
  workOrderVersion: number
  actualActions: string
  actionResult: string
  evidence: string
  performedAt: string
  actorId: string
  reason: string
  createdAt: string
}
interface Page {
  items: Disposition[]
  total: number
  page: number
  size: number
}
const result = ref<Page>({ items: [], total: 0, page: 1, size: 20 }),
  loading = ref(false),
  error = ref(''),
  opened = ref(false)
const lifetime = new AbortController()
async function load(page = 1) {
  if (loading.value) return
  opened.value = true
  loading.value = true
  error.value = ''
  try {
    result.value = await createApi(props.authorization).request<Page>(
      '/work-orders/' +
        encodeURIComponent(props.workOrderId) +
        '/dispositions?page=' +
        page +
        '&size=20',
      { signal: lifetime.signal },
    )
  } catch (cause) {
    if (lifetime.signal.aborted) return
    result.value = { items: [], total: 0, page: 1, size: 20 }
    error.value = errorMessage(cause)
    if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) emit('denied', cause)
  } finally {
    loading.value = false
  }
}
onUnmounted(() => lifetime.abort())
</script>
<template>
  <section class="disposition-history">
    <h5>实际处置版本</h5>
    <p>每次提交的正文、结果和证据独立保留，可追溯原始处置。</p>
    <el-button :loading="loading" @click="load()">
      {{ loading ? '正在读取…' : opened ? '刷新处置版本' : '查看处置版本' }}
    </el-button>
    <el-alert
      v-if="error"
      class="disposition-alert"
      type="error"
      :title="error"
      :closable="false"
      show-icon
    />
    <template v-if="opened">
      <div v-if="loading" class="state-block"><el-skeleton :rows="3" animated /></div>
      <el-empty v-else-if="!result.items.length" description="暂无实际处置记录" :image-size="64" />
      <el-card
        v-for="item in result.items"
        v-else
        :key="item.dispositionId"
        shadow="never"
        class="disposition-card"
      >
        <template #header>
          <el-tag effect="plain">工单版本 {{ item.workOrderVersion }}</el-tag>
        </template>
        <el-descriptions :column="1" size="small" border>
          <el-descriptions-item label="实际措施">{{ item.actualActions }}</el-descriptions-item>
          <el-descriptions-item label="执行结果">{{ item.actionResult }}</el-descriptions-item>
          <el-descriptions-item label="证据">{{ item.evidence }}</el-descriptions-item>
          <el-descriptions-item label="执行时间">
            {{ formatTime(item.performedAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="提交说明">{{ item.reason }}</el-descriptions-item>
        </el-descriptions>
        <p class="disposition-meta">{{ item.actorId }} · {{ formatTime(item.createdAt) }}</p>
      </el-card>
      <el-pagination
        v-if="result.total > result.size"
        class="disposition-pager"
        layout="prev, pager, next"
        :current-page="result.page"
        :page-size="result.size"
        :total="result.total"
        :disabled="loading"
        @current-change="load"
      />
    </template>
  </section>
</template>
<style scoped>
.disposition-history {
  border-top: 1px solid var(--ui-line);
  padding-top: 12px;
  margin-top: 20px;
}
.disposition-history p {
  color: var(--ui-muted);
  font-size: 12px;
}
.disposition-alert {
  margin-top: 10px;
}
.state-block {
  padding: 8px 0;
}
.disposition-card {
  margin-top: 12px;
  overflow-wrap: anywhere;
}
.disposition-meta {
  margin-top: 10px;
}
.disposition-pager {
  margin-top: 12px;
  justify-content: flex-start;
}
</style>
