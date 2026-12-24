<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { formatTime } from '@/utils/presentation'
import {
  createToolEvidenceLoader,
  toolNameLabel,
  toolObservationLabel,
  toolOriginLabel,
  toolStatusLabel,
  toolStatusTone,
} from '@/api/tools'
import type { ServiceTarget, TargetRequest, ToolEvidenceState } from '@/api/tools'

const props = defineProps<{
  sessionId?: string
  authorization: string
  service?: string
  environment?: string
  status?: string
  refreshToken?: string
}>()
const emit = defineEmits<{ denied: [cause: ApiError] }>()
const lifetime = new AbortController()
const state = ref<ToolEvidenceState>({ loading: false, calls: [], evidence: [], error: '' })
const targets = ref<ServiceTarget[]>([])
const isAdmin = ref(false),
  targetSaving = ref(false)
const selectedTarget = ref(''),
  targetError = ref(''),
  targetNotice = ref('')
const api = createApi(props.authorization)
const emptyTarget = (): TargetRequest => ({
  service: props.service ?? '',
  environment: props.environment ?? 'dev',
  displayName: '',
  enabled: true,
  provider: 'SELF',
  metricsUrl: null,
  tracesUrl: null,
  logsUrl: null,
  healthUrl: null,
  externalServiceName: null,
  logLabel: null,
  expectedVersion: null,
})
const form = ref<TargetRequest>(emptyTarget())
const selectedCurrent = computed(() =>
  targets.value.find((target) => target.id === selectedTarget.value),
)
const targetOptions = computed(() =>
  targets.value.map((target) => ({
    value: target.id,
    label: `${target.displayName} · ${target.service} / ${target.environment} · v${target.version}`,
  })),
)
const originTone = (origin: string | null) =>
  origin === 'MOCK' ? 'warning' : origin === 'CONFIGURATION' ? 'info' : 'info'
const statusTone = (status: string): 'success' | 'warning' | 'danger' | 'primary' | 'info' => {
  const tone = toolStatusTone(status)
  if (tone === 'success') return 'success'
  if (tone === 'warning') return 'warning'
  if (tone === 'danger') return 'danger'
  if (tone === 'running') return 'primary'
  return 'info'
}
const originText = (call: { origin: string | null; observations: unknown[] }): string =>
  call.origin === 'MOCK' || call.origin === 'CONFIGURATION' || call.observations.length
    ? toolOriginLabel(call.origin)
    : '无可用观测'
const needsFullData = (status: string): boolean =>
  ['TIMEOUT', 'FAILED', 'DENIED', 'NOT_CONFIGURED'].includes(status)

function clearSensitive(): void {
  state.value = { loading: false, calls: [], evidence: [], error: '' }
  targets.value = []
  isAdmin.value = false
  selectedTarget.value = ''
  form.value = emptyTarget()
  targetNotice.value = ''
}
const loader = createToolEvidenceLoader(
  props.authorization,
  (value) => {
    state.value = value
  },
  (cause) => {
    clearSensitive()
    emit('denied', cause)
  },
)
async function refresh(): Promise<void> {
  if (!props.sessionId || lifetime.signal.aborted) {
    state.value = { loading: false, calls: [], evidence: [], error: '' }
    return
  }
  await loader.load(props.sessionId, lifetime.signal)
}
async function loadTargets(): Promise<void> {
  try {
    const values = await api.request<ServiceTarget[]>('/tool-targets', { signal: lifetime.signal })
    if (lifetime.signal.aborted) return
    if (!Array.isArray(values))
      throw new ApiError(200, 'INVALID_TOOL_TARGETS', '工具目标列表格式不正确')
    targets.value = values
    isAdmin.value = true
    if (!selectedTarget.value)
      selectedTarget.value =
        values.find(
          (target) => target.service === props.service && target.environment === props.environment,
        )?.id ?? ''
    resetForm()
  } catch (cause) {
    if (lifetime.signal.aborted) return
    if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) {
      targets.value = []
      isAdmin.value = false
      selectedTarget.value = ''
      form.value = emptyTarget()
      if (cause.status === 401) {
        clearSensitive()
        emit('denied', cause)
      }
      return
    }
    targetError.value = errorMessage(cause)
  }
}
function resetForm(): void {
  const target = selectedCurrent.value
  form.value = target
    ? {
        service: target.service,
        environment: target.environment,
        displayName: target.displayName,
        enabled: target.enabled,
        provider: target.provider,
        metricsUrl: target.metricsUrl,
        tracesUrl: target.tracesUrl,
        logsUrl: target.logsUrl,
        healthUrl: target.healthUrl,
        externalServiceName: target.externalServiceName,
        logLabel: target.logLabel,
        expectedVersion: target.version,
      }
    : emptyTarget()
  targetError.value = ''
  targetNotice.value = ''
}
async function saveTarget(): Promise<void> {
  if (!isAdmin.value || targetSaving.value) return
  targetSaving.value = true
  targetError.value = ''
  targetNotice.value = ''
  try {
    const target = await api.request<ServiceTarget>('/tool-targets', {
      method: 'POST',
      body: JSON.stringify(form.value),
      signal: lifetime.signal,
    })
    if (lifetime.signal.aborted) return
    targets.value = [target, ...targets.value.filter((value) => value.id !== target.id)]
    selectedTarget.value = target.id
    resetForm()
    targetNotice.value = '目标配置已保存，新的诊断将使用此版本；历史证据仍保留原目标版本。'
  } catch (cause) {
    if (lifetime.signal.aborted) return
    if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) {
      clearSensitive()
      emit('denied', cause)
    } else if (cause instanceof ApiError && cause.status === 409) {
      await loadTargets()
      targetError.value = '目标配置已更新，请核对最新版本后重新保存。'
    } else targetError.value = errorMessage(cause)
  } finally {
    targetSaving.value = false
  }
}
watch(
  () => [props.sessionId, props.refreshToken],
  () => {
    void refresh()
  },
  { immediate: true },
)
onMounted(() => {
  void loadTargets()
})
onUnmounted(() => {
  lifetime.abort()
  loader.dispose()
})
</script>

<template>
  <section class="tool-evidence-panel" aria-label="只读工具证据">
    <header class="tools-heading">
      <div>
        <h4>只读工具证据</h4>
        <p>
          真实数据、配置证据和模拟数据分别标注。查询窗口用于限定请求范围，当前快照不代表窗口内的统计结果。
        </p>
      </div>
      <el-button v-if="sessionId" text type="primary" :disabled="state.loading" @click="refresh">
        刷新工具证据
      </el-button>
    </header>
    <el-alert
      v-if="state.error"
      class="tool-alert"
      type="error"
      :title="state.error"
      :closable="false"
      show-icon
    />
    <div v-if="state.loading" class="state-block"><el-skeleton :rows="3" animated /></div>
    <el-empty
      v-else-if="sessionId && !state.calls.length"
      description="此会话尚无工具调用记录。"
      :image-size="64"
    />
    <el-empty
      v-else-if="!sessionId"
      description="开始诊断后，可在这里查看工具调用阶段、实际来源和证据。"
      :image-size="64"
    />
    <el-card v-for="call in state.calls" :key="call.toolCallId" shadow="never" class="tool-call">
      <template #header>
        <el-space wrap size="small">
          <strong>{{ toolNameLabel(call.tool) }}</strong>
          <el-tag size="small" :type="statusTone(call.status)" effect="light">
            {{ toolStatusLabel(call.status) }}
          </el-tag>
          <el-tag
            size="small"
            :type="originTone(call.origin)"
            :effect="call.origin === 'MOCK' ? 'plain' : 'light'"
          >
            {{ originText(call) }}
          </el-tag>
        </el-space>
      </template>
      <el-alert
        v-if="!call.current"
        type="warning"
        title="此工具证据已失效或不再授权，结果内容已隐藏。"
        :closable="false"
        show-icon
      />
      <template v-else>
        <p v-if="call.summary" class="tool-summary">{{ call.summary }}</p>
        <p class="tool-muted">
          {{ call.sourceType || '尚无来源类型' }} · {{ call.service }} / {{ call.environment
          }}<span v-if="call.durationMs !== null"> · 耗时 {{ call.durationMs }} ms</span>
        </p>
        <p v-if="call.queryStartAt && call.queryEndAt" class="tool-muted">
          请求查询窗口：{{ formatTime(call.queryStartAt) }} 至 {{ formatTime(call.queryEndAt) }}
        </p>
        <p class="tool-muted">
          开始：{{ formatTime(call.startedAt)
          }}<span v-if="call.completedAt"> · 完成：{{ formatTime(call.completedAt) }}</span>
        </p>
        <el-alert
          v-if="call.errorCode && call.errorCode !== 'OK'"
          type="error"
          :closable="false"
          show-icon
          :title="
            (call.status === 'PARTIAL' ? '结果限制码' : '安全错误码') +
            '：' +
            call.errorCode +
            (needsFullData(call.status) ? '。此状态未获取完整可用数据。' : '')
          "
        />
        <el-descriptions v-if="call.observations.length" class="tool-observations" :column="1" border size="small">
          <el-descriptions-item
            v-for="(observation, index) in call.observations"
            :key="index"
            :label="toolObservationLabel(observation.name)"
          >
            {{ observation.value + (observation.unit ? ' ' + observation.unit : '') }}
            <small v-if="observation.observedAt" class="obs-meta">
              观测时间 {{ formatTime(observation.observedAt) }}
            </small>
            <small v-if="observation.traceId" class="obs-meta">Trace {{ observation.traceId }}</small>
          </el-descriptions-item>
        </el-descriptions>
      </template>
    </el-card>
    <el-collapse v-if="state.evidence.length" class="evidence-collapse">
      <el-collapse-item :title="'统一证据记录（' + state.evidence.length + '）'" name="evidence">
        <el-space direction="vertical" fill size="small">
          <el-card
            v-for="item in state.evidence"
            :key="item.evidenceId"
            shadow="never"
            class="evidence-record"
          >
            <template #header>
              <el-space wrap size="small">
                <strong>{{ item.sourceType }}</strong>
                <el-tag size="small" :type="originTone(item.origin)" effect="light">
                  {{ toolOriginLabel(item.origin) }}
                </el-tag>
              </el-space>
            </template>
            <p class="tool-muted">
              <el-tag v-if="item.sensitivity === 'RESTRICTED'" size="small" type="danger" effect="plain">
                敏感证据 · 仅管理员
              </el-tag>
              <el-tag v-else-if="item.sensitivity === 'INTERNAL'" size="small" type="warning" effect="plain">
                内部证据 · 按服务和环境授权
              </el-tag>
              <span v-if="item.expiryAt"> · 有效至 {{ formatTime(item.expiryAt) }}</span>
            </p>
            <el-alert
              v-if="!item.current"
              type="warning"
              title="证据已失效或不再授权，内容已隐藏。"
              :closable="false"
              show-icon
            />
            <template v-else>
              <p class="tool-summary">{{ item.summary }}</p>
              <p class="tool-muted">
                状态 {{ toolStatusLabel(item.status)
                }}<span v-if="item.observedAt"> · 观测时间 {{ formatTime(item.observedAt) }}</span>
              </p>
              <el-descriptions
                v-if="item.observations.length"
                class="tool-observations"
                :column="1"
                border
                size="small"
              >
                <el-descriptions-item
                  v-for="(observation, index) in item.observations"
                  :key="index"
                  :label="toolObservationLabel(observation.name)"
                >
                  {{ observation.value }} {{ observation.unit || '' }}
                  <small v-if="observation.observedAt" class="obs-meta">
                    {{ formatTime(observation.observedAt) }}
                  </small>
                </el-descriptions-item>
              </el-descriptions>
              <p class="tool-muted evidence-ids">
                证据 {{ item.evidenceId }} · 调用 {{ item.toolCallId }} · 目标版本
                {{ item.targetVersion }}
              </p>
            </template>
          </el-card>
        </el-space>
      </el-collapse-item>
    </el-collapse>
    <el-collapse v-if="isAdmin" class="target-collapse">
      <el-collapse-item title="服务工具目标配置 · 管理员" name="targets">
        <p class="tool-muted">
          仅管理员管理固定目标；普通诊断请求不会提交 URL。保存配置不会触发工具调用。
        </p>
        <el-alert
          v-if="targetError"
          class="tool-alert"
          type="error"
          :title="targetError"
          :closable="false"
          show-icon
        />
        <el-alert
v-if="targetNotice"
          role="status"
          class="tool-alert"
          type="success"
          :title="targetNotice"
          :closable="false"
          show-icon
        />
        <el-form label-position="top" class="target-form" @submit.prevent="saveTarget">
          <el-form-item label="已有目标">
            <el-select
              v-model="selectedTarget"
              placeholder="新建目标"
              class="target-select"
              @change="resetForm"
            >
              <el-option value="" label="新建目标" />
              <el-option
                v-for="option in targetOptions"
                :key="option.value"
                :value="option.value"
                :label="option.label"
              />
            </el-select>
          </el-form-item>
          <div class="target-grid">
            <el-form-item label="服务名">
              <el-input
                v-model="form.service"
                required
                maxlength="120"
                :readonly="!!selectedCurrent"
              />
            </el-form-item>
            <el-form-item label="环境">
              <el-select v-model="form.environment" :disabled="!!selectedCurrent">
                <el-option value="dev" label="dev" />
                <el-option value="test" label="test" />
                <el-option value="staging" label="staging" />
                <el-option value="prod" label="prod" />
              </el-select>
            </el-form-item>
            <el-form-item label="显示名称">
              <el-input v-model="form.displayName" required maxlength="200" />
            </el-form-item>
            <el-form-item label="数据提供方">
              <el-select v-model="form.provider">
                <el-option value="SELF" label="本机应用自身（SELF）" />
                <el-option value="HTTP" label="管理员配置的 HTTP 服务" />
              </el-select>
            </el-form-item>
          </div>
          <el-form-item>
            <el-checkbox v-model="form.enabled">启用此目标</el-checkbox>
          </el-form-item>
          <template v-if="form.provider === 'HTTP'">
            <div class="target-grid">
              <el-form-item label="指标 API URL">
                <el-input v-model="form.metricsUrl" maxlength="2000" />
              </el-form-item>
              <el-form-item label="链路 API URL">
                <el-input v-model="form.tracesUrl" maxlength="2000" />
              </el-form-item>
              <el-form-item label="日志 API URL">
                <el-input v-model="form.logsUrl" maxlength="2000" />
              </el-form-item>
              <el-form-item label="健康 API URL">
                <el-input v-model="form.healthUrl" maxlength="2000" />
              </el-form-item>
              <el-form-item label="外部服务名">
                <el-input v-model="form.externalServiceName" maxlength="200" />
              </el-form-item>
              <el-form-item label="日志标签">
                <el-input v-model="form.logLabel" maxlength="200" />
              </el-form-item>
            </div>
            <p class="tool-muted">请填写后端允许的固定地址；不支持在 URL 中携带密钥或账号密码。</p>
          </template>
          <p class="tool-muted">配置版本：{{ form.expectedVersion ?? '新建' }}</p>
          <el-button type="primary" native-type="submit" :loading="targetSaving">
            {{ targetSaving ? '正在保存…' : '保存目标配置' }}
          </el-button>
        </el-form>
      </el-collapse-item>
    </el-collapse>
  </section>
</template>

<style scoped>
.tool-evidence-panel {
  margin-top: 20px;
  padding-top: 18px;
  border-top: 1px solid var(--ui-line);
}
.tools-heading {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 10px;
  flex-wrap: wrap;
}
.tools-heading h4 {
  margin: 0 0 8px;
  font-size: 14px;
}
.tools-heading p,
.tool-muted {
  color: var(--ui-muted);
  font-size: 12px;
  line-height: 1.8;
}
.tools-heading p {
  max-width: 600px;
  margin: 0;
}
.tool-alert {
  margin-block: 10px;
}
.state-block {
  padding: 8px 0;
}
.tool-call {
  margin-top: 12px;
  overflow-wrap: anywhere;
}
.tool-summary {
  white-space: pre-wrap;
  line-height: 1.8;
  font-size: 13px;
}
.tool-observations {
  margin-top: 10px;
}
.obs-meta {
  display: block;
  font-size: 11px;
  color: var(--ui-muted);
  margin-top: 4px;
}
.evidence-collapse,
.target-collapse {
  margin-top: 16px;
}
.evidence-record {
  overflow-wrap: anywhere;
}
.evidence-ids {
  margin-top: 8px;
}
.target-form {
  padding-top: 4px;
}
.target-select {
  width: 100%;
}
.target-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 12px;
}
@media (max-width: 600px) {
  .target-grid {
    grid-template-columns: 1fr;
  }
}
</style>
