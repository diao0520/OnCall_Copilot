<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { formatTime } from '@/utils/presentation'

interface ChannelState {
  runtimeEnabled: boolean
  paused: boolean
  version: number
  updatedBy: string | null
  updatedAt: string | null
}
const props = defineProps<{ authorization: string }>()
const emit = defineEmits<{ unauthorized: [] }>()
const api = createApi(props.authorization)
const path = '/admin/notification-channels/wecom'
const lifetime = new AbortController()
const state = ref<ChannelState>()
const action = ref<boolean>()
const reason = ref('')
const confirmed = ref(false)
const error = ref('')
const loading = ref(true)
const saving = ref(false)
function fail(cause: unknown) {
  if (lifetime.signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
  else error.value = errorMessage(cause)
}
async function load() {
  loading.value = true
  state.value = undefined
  error.value = ''
  try {
    const result = await api.request<ChannelState>(path, { signal: lifetime.signal })
    if (!lifetime.signal.aborted) state.value = result
  } catch (cause) {
    fail(cause)
  } finally {
    loading.value = false
  }
}
function preview() {
  if (!state.value) return
  action.value = !state.value.paused
  reason.value = ''
  confirmed.value = false
}
async function save() {
  if (
    !state.value ||
    action.value === undefined ||
    !confirmed.value ||
    !reason.value.trim() ||
    saving.value
  )
    return
  saving.value = true
  error.value = ''
  try {
    const result = await api.request<ChannelState>(path, {
      method: 'PUT',
      body: JSON.stringify({
        paused: action.value,
        expectedVersion: state.value.version,
        reason: reason.value.trim(),
      }),
      signal: lifetime.signal,
    })
    if (lifetime.signal.aborted) return
    state.value = result
    action.value = undefined
  } catch (cause) {
    if (lifetime.signal.aborted) return
    if (cause instanceof ApiError && [403, 409].includes(cause.status)) {
      action.value = undefined
      await load()
    }
    fail(cause)
  } finally {
    saving.value = false
  }
}
onMounted(() => void load())
onUnmounted(() => lifetime.abort())
</script>

<template>
  <section class="channel-admin">
    <h2>企业微信通知通道</h2>
    <div v-if="loading" class="state-block"><el-skeleton :rows="3" animated /></div>
    <el-alert
      v-if="error"
      class="error-banner"
      type="error"
      :title="error"
      :closable="false"
      show-icon
    />
    <template v-if="state">
      <el-descriptions :column="1" size="small" border>
        <el-descriptions-item label="服务端通知开关">
          <el-tag :type="state.runtimeEnabled ? 'success' : 'info'" effect="light">
            {{ state.runtimeEnabled ? '已启用' : '已关闭' }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="通道控制">
          <el-tag :type="state.paused ? 'warning' : 'success'" effect="light">
            {{ state.paused ? '已暂停' : '允许认领' }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item v-if="state.updatedAt" label="最近修改">
          {{ state.updatedBy }} · {{ formatTime(state.updatedAt) }}
        </el-descriptions-item>
      </el-descriptions>
      <p class="channel-hint">
        机器人地址和密钥由服务端管理。仅在服务端启用且通道未暂停时才会认领。
      </p>
      <el-button v-if="action === undefined" @click="preview">
        {{ state.paused ? '恢复通知' : '暂停通知' }}
      </el-button>
    </template>
    <el-form v-if="action !== undefined && state" class="action-panel" label-position="top">
      <h3>{{ action ? '确认暂停通知' : '确认恢复通知' }}</h3>
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        :title="
          action
            ? '暂停后不再认领新任务。已经认领的发送可能继续。'
            : '恢复后可能发送仍符合投递条件的积压。'
        "
      />
      <el-form-item label="变更原因">
        <el-input v-model="reason" type="textarea" :rows="2" maxlength="1500" show-word-limit />
      </el-form-item>
      <el-form-item>
        <el-checkbox v-model="confirmed">我已核对变更影响</el-checkbox>
      </el-form-item>
      <el-space>
        <el-button :disabled="saving" @click="action = undefined">取消</el-button>
        <el-button
          type="primary"
          :disabled="saving || !confirmed || !reason.trim()"
          :loading="saving"
          @click="save"
        >
          保存通道控制
        </el-button>
      </el-space>
    </el-form>
  </section>
</template>

<style scoped>
.channel-admin {
  padding: 16px;
  display: grid;
  gap: 12px;
}
.state-block {
  padding: 8px 0;
}
.channel-hint {
  color: var(--ui-muted);
  font-size: 12px;
  margin: 0;
}
.action-panel {
  display: grid;
  gap: 8px;
}
</style>
