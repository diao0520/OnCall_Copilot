<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { formatTime } from '@/utils/presentation'

interface Entry {
  kind: string
  id: string
  parentId: string
  status: string
  occurredAt: string
}
const labels: Record<string, string> = {
  DELIVERY: '接收记录',
  REQUEST: '请求关联',
  ALERT: '告警',
  ALERT_OUTBOX: '告警投递',
  DIAGNOSIS: '诊断',
  APPROVAL: '处置审批',
  WORK_ORDER: '工单',
  RECOVERY_CHECK: '恢复验证',
  RECOVERY_OVERRIDE: '例外关闭',
  POSTMORTEM: '复盘',
  POSTMORTEM_REVISION: '复盘修订',
  KNOWLEDGE_BACKFILL: '知识回灌',
  NOTIFICATION: '通知任务',
}
const props = defineProps<{ incidentId: string; authorization: string }>()
const emit = defineEmits<{ unauthorized: [] }>()
const controller = new AbortController()
const items = ref<Entry[]>([])
const page = ref(1)
const more = ref(false)
const loading = ref(false)
const error = ref('')
async function load(next = 1) {
  if (loading.value) return
  loading.value = true
  error.value = ''
  try {
    const response = await createApi(props.authorization).request<{
      items: Entry[]
      page: number
      more: boolean
    }>('/incidents/' + encodeURIComponent(props.incidentId) + '/trace?page=' + next, {
      signal: controller.signal,
    })
    items.value = response.items
    more.value = response.more
    page.value = response.page
  } catch (cause) {
    if (controller.signal.aborted) return
    items.value = []
    if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
    else error.value = errorMessage(cause)
  } finally {
    loading.value = false
  }
}
onMounted(() => load())
onUnmounted(() => controller.abort())
</script>
<template>
  <section aria-label="业务追踪" class="trace-panel">
    <div v-if="loading" class="state-block">
      <el-skeleton :rows="4" animated />
    </div>
    <el-alert v-else-if="error" type="error" :title="error" :closable="false" show-icon />
    <el-empty v-else-if="!items.length" description="暂无关联记录。" :image-size="72" />
    <el-timeline v-else>
      <el-timeline-item
        v-for="item in items"
        :key="item.kind + ':' + item.id + ':' + item.parentId"
        :timestamp="formatTime(item.occurredAt)"
        placement="top"
      >
        <el-space wrap size="small">
          <el-tag size="small" effect="plain">{{ labels[item.kind] ?? item.kind }}</el-tag>
          <el-tag size="small" type="info" effect="plain">{{ item.status }}</el-tag>
        </el-space>
        <p class="trace-id">
          <code>{{ item.id }}</code>
        </p>
        <p class="trace-parent">
          上游 <code>{{ item.parentId }}</code>
        </p>
      </el-timeline-item>
    </el-timeline>
    <el-pagination
      v-if="page > 1 || more"
      class="trace-pager"
      layout="prev, pager, next"
      :current-page="page"
      :page-count="more ? page + 1 : page"
      :disabled="loading"
      @current-change="load"
    />
  </section>
</template>
<style scoped>
.trace-panel {
  overflow-wrap: anywhere;
}
.state-block {
  padding: 8px 0;
}
.trace-id,
.trace-parent {
  margin-block: 4px;
  font-size: 13px;
}
.trace-pager {
  margin-top: 12px;
  justify-content: flex-start;
}
</style>
