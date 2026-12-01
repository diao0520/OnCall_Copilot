<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import type { ActiveMaintenanceSilence } from '@/utils/alert-policy'
import { formatTime } from '@/utils/presentation'

const props = defineProps<{ incidentId: string; authorization: string }>()
const emit = defineEmits<{ expired: [] }>()
const api = createApi(props.authorization)
const lifetime = new AbortController()
const { signal } = lifetime
const rows = ref<ActiveMaintenanceSilence[]>([])
const loading = ref(false)
const error = ref('')

async function refresh(): Promise<void> {
  if (loading.value) return
  loading.value = true
  error.value = ''
  try {
    rows.value = await api.request<ActiveMaintenanceSilence[]>(
      '/incidents/' + encodeURIComponent(props.incidentId) + '/maintenance-silences',
      { signal },
    )
  } catch (cause) {
    if (signal.aborted) return
    if (cause instanceof ApiError && cause.status === 401) emit('expired')
    else error.value = errorMessage(cause)
  } finally {
    loading.value = false
  }
}

defineExpose({ refresh })
onMounted(refresh)
onUnmounted(() => lifetime.abort())
</script>

<template>
  <section class="incident-silences" aria-label="事件维护静默">
    <div v-if="loading" class="state-block">
      <el-skeleton :rows="2" animated />
    </div>
    <el-result v-else-if="error" icon="error" title="维护静默加载失败" :sub-title="error">
      <template #extra>
        <el-button type="primary" @click="refresh">重试</el-button>
      </template>
    </el-result>
    <el-empty v-else-if="!rows.length" description="暂无生效中的维护静默" :image-size="72" />
    <el-space v-else direction="vertical" fill size="small" class="silence-list">
      <el-card v-for="row in rows" :key="row.id" shadow="never">
        <template #header>
          <el-tag type="warning" effect="light">静默生效</el-tag>
        </template>
        <el-descriptions :column="1" size="small" border>
          <el-descriptions-item label="结束时间">{{ formatTime(row.endsAt) }}</el-descriptions-item>
          <el-descriptions-item label="静默原因">{{ row.reason }}</el-descriptions-item>
        </el-descriptions>
      </el-card>
    </el-space>
  </section>
</template>

<style scoped>
.incident-silences {
  padding: 20px 30px;
  overflow-wrap: anywhere;
}
.state-block {
  padding: 8px 0;
}
.silence-list {
  width: 100%;
}
</style>
