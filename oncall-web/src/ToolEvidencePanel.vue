<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, createApi, errorMessage } from './api'
import { formatTime } from './presentation'
import {
  createToolEvidenceLoader,
  toolNameLabel,
  toolObservationLabel,
  toolOriginLabel,
  toolStatusLabel,
  toolStatusTone,
} from './tools'
import type { ServiceTarget, TargetRequest, ToolEvidenceState } from './tools'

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
      <button v-if="sessionId" class="text-button" :disabled="state.loading" @click="refresh">
        刷新工具证据
      </button>
    </header>
    <p v-if="state.error" class="tool-error" role="alert">{{ state.error }}</p>
    <p v-if="state.loading" class="tool-muted" role="status">正在重新核对工具证据权限…</p>
    <p v-else-if="sessionId && !state.calls.length" class="tool-muted">此会话尚无工具调用记录。</p>
    <p v-else-if="!sessionId" class="tool-muted">
      开始诊断后，可在这里查看工具调用阶段、实际来源和证据。
    </p>
    <article v-for="call in state.calls" :key="call.toolCallId" class="tool-call">
      <div class="tool-call-heading">
        <strong>{{ toolNameLabel(call.tool) }}</strong
        ><span class="tool-badge" :class="toolStatusTone(call.status)">{{
          toolStatusLabel(call.status)
        }}</span
        ><span
          class="tool-origin"
          :class="{
            simulated: call.origin === 'MOCK',
            configuration: call.origin === 'CONFIGURATION',
          }"
          >{{ call.origin === 'MOCK' || call.origin === 'CONFIGURATION' || call.observations.length ? toolOriginLabel(call.origin) : '无可用观测' }}</span
        >
      </div>
      <p v-if="!call.current" class="tool-error">此工具证据已失效或不再授权，结果内容已隐藏。</p>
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
        <p v-if="call.errorCode && call.errorCode !== 'OK'" class="tool-error">
          {{ call.status === 'PARTIAL' ? '结果限制码' : '安全错误码' }}：{{ call.errorCode }}。<span
            v-if="['TIMEOUT', 'FAILED', 'DENIED', 'NOT_CONFIGURED'].includes(call.status)"
            >此状态未获取完整可用数据。</span
          >
        </p>
        <dl v-if="call.observations.length" class="tool-observations">
          <div v-for="(observation, index) in call.observations" :key="index">
            <dt>{{ toolObservationLabel(observation.name) }}</dt>
            <dd>
              {{ observation.value + (observation.unit ? ' ' + observation.unit : '')
              }}<small v-if="observation.observedAt"
                >观测时间 {{ formatTime(observation.observedAt) }}</small
              ><small v-if="observation.traceId">Trace {{ observation.traceId }}</small>
            </dd>
          </div>
        </dl>
      </template>
    </article>
    <details v-if="state.evidence.length" class="evidence-records">
      <summary>统一证据记录（{{ state.evidence.length }}）</summary>
      <article v-for="item in state.evidence" :key="item.evidenceId" class="evidence-record">
        <strong>{{ item.sourceType }}</strong
        ><span
          class="tool-origin"
          :class="{
            simulated: item.origin === 'MOCK',
            configuration: item.origin === 'CONFIGURATION',
          }"
          >{{ toolOriginLabel(item.origin) }}</span
        >
        <p v-if="!item.current" class="tool-error">证据已失效或不再授权，内容已隐藏。</p>
        <template v-else
          ><p class="tool-summary">{{ item.summary }}</p>
          <p class="tool-muted">
            状态 {{ toolStatusLabel(item.status)
            }}<span v-if="item.observedAt"> · 观测时间 {{ formatTime(item.observedAt) }}</span>
          </p>
          <dl v-if="item.observations.length" class="tool-observations">
            <div v-for="(observation, index) in item.observations" :key="index">
              <dt>{{ toolObservationLabel(observation.name) }}</dt>
              <dd>
                {{ observation.value }} {{ observation.unit || ''
                }}<small v-if="observation.observedAt">{{
                  formatTime(observation.observedAt)
                }}</small>
              </dd>
            </div>
          </dl>
          <small class="tool-muted"
            >证据 {{ item.evidenceId }} · 调用 {{ item.toolCallId }} · 目标版本
            {{ item.targetVersion }}</small
          ></template
        >
      </article>
    </details>
    <details v-if="isAdmin" class="target-management">
      <summary>服务工具目标配置 · 管理员</summary>
      <p class="tool-muted">
        仅管理员管理固定目标；普通诊断请求不会提交 URL。保存配置不会触发工具调用。
      </p>
      <p v-if="targetError" class="tool-error" role="alert">{{ targetError }}</p>
      <p v-if="targetNotice" class="tool-notice" role="status">{{ targetNotice }}</p>
      <form @submit.prevent="saveTarget">
        <label
          >已有目标<select v-model="selectedTarget" @change="resetForm">
            <option value="">新建目标</option>
            <option v-for="target in targets" :key="target.id" :value="target.id">
              {{ target.displayName }} · {{ target.service }} / {{ target.environment }} · v{{
                target.version
              }}
            </option>
          </select></label
        >
        <div class="target-grid">
          <label
            >服务名<input
              v-model="form.service"
              required
              maxlength="120"
              :readonly="!!selectedCurrent" /></label
          ><label
            >环境<select v-model="form.environment" :disabled="!!selectedCurrent">
              <option>dev</option>
              <option>test</option>
              <option>staging</option>
              <option>prod</option>
            </select></label
          ><label>显示名称<input v-model="form.displayName" required maxlength="200" /></label
          ><label
            >数据提供方<select v-model="form.provider">
              <option value="SELF">本机应用自身（SELF）</option>
              <option value="HTTP">管理员配置的 HTTP 服务</option>
            </select></label
          >
        </div>
        <label class="target-enable"
          ><input v-model="form.enabled" type="checkbox" />启用此目标</label
        ><template v-if="form.provider === 'HTTP'"
          ><div class="target-grid">
            <label
              >指标 API URL<input v-model="form.metricsUrl" type="url" maxlength="2000" /></label
            ><label
              >链路 API URL<input v-model="form.tracesUrl" type="url" maxlength="2000" /></label
            ><label>日志 API URL<input v-model="form.logsUrl" type="url" maxlength="2000" /></label
            ><label
              >健康 API URL<input v-model="form.healthUrl" type="url" maxlength="2000" /></label
            ><label>外部服务名<input v-model="form.externalServiceName" maxlength="200" /></label
            ><label>日志标签<input v-model="form.logLabel" maxlength="200" /></label>
          </div>
          <p class="tool-muted">
            请填写后端允许的固定地址；不支持在 URL 中携带密钥或账号密码。
          </p></template
        >
        <p class="tool-muted">配置版本：{{ form.expectedVersion ?? '新建' }}</p>
        <button class="primary" :disabled="targetSaving">
          {{ targetSaving ? '正在保存…' : '保存目标配置' }}
        </button>
      </form>
    </details>
  </section>
</template>

<style scoped>
.tool-evidence-panel {
  margin-top: 20px;
  padding-top: 18px;
  border-top: 1px solid #e4eaf0;
}
.tools-heading,
.tool-call-heading {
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
  color: #63748a;
  font-size: 12px;
  line-height: 1.8;
}
.tools-heading p {
  max-width: 600px;
  margin: 0;
}
.tool-call,
.evidence-record {
  border: 1px solid #dde5ed;
  border-radius: 9px;
  padding: 12px;
  margin-top: 12px;
  overflow-wrap: anywhere;
}
.tool-call-heading {
  justify-content: flex-start;
  align-items: center;
}
.tool-call-heading strong {
  font-size: 13px;
}
.tool-badge,
.tool-origin {
  font-size: 11px;
  padding: 3px 7px;
  border-radius: 4px;
  background: #edf1f6;
  color: #42556e;
}
.tool-badge.success {
  background: #e6f4ee;
  color: #176747;
}
.tool-badge.warning {
  background: #fff3d8;
  color: #8a611b;
}
.tool-badge.danger {
  background: #fff0eb;
  color: #a0452b;
}
.tool-badge.running {
  background: #e9f1ff;
  color: #3562a3;
}
.tool-origin.simulated {
  background: #fff0db;
  color: #91531d;
  border: 1px dashed #b87c31;
}
.tool-origin.configuration {
  background: #f0eaff;
  color: #6b4898;
}
.tool-summary {
  white-space: pre-wrap;
  line-height: 1.8;
  font-size: 13px;
}
.tool-error {
  font-size: 12px;
  color: #a3442e;
  line-height: 1.8;
}
.tool-notice {
  color: #176747;
  font-size: 12px;
}
.tool-observations {
  margin: 10px 0 0;
}
.tool-observations > div {
  display: grid;
  grid-template-columns: minmax(100px, 1fr) 2fr;
  padding: 7px 0;
  border-top: 1px solid #edf0f4;
  gap: 10px;
  font-size: 12px;
}
.tool-observations dt {
  color: #63748a;
}
.tool-observations dd {
  margin: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.tool-observations small {
  display: block;
  font-size: 11px;
  color: #63748a;
  margin-top: 4px;
}
.evidence-records,
.target-management {
  margin-top: 16px;
  font-size: 12px;
}
.evidence-records summary,
.target-management summary {
  cursor: pointer;
  font-weight: 600;
  padding: 5px 0;
}
.evidence-record .tool-origin {
  margin-left: 8px;
}
.target-management form {
  padding-top: 12px;
}
.target-management label {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 12px;
  margin-bottom: 12px;
}
.target-management input,
.target-management select {
  padding: 8px;
  border: 1px solid #cdd8e3;
  border-radius: 5px;
  width: 100%;
  box-sizing: border-box;
  background: #fff;
  color: inherit;
}
.target-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 12px;
}
.target-management label.target-enable {
  flex-direction: row;
  align-items: center;
}
.target-enable input {
  width: auto;
}
@media (max-width: 600px) {
  .target-grid {
    grid-template-columns: 1fr;
  }
  .tool-observations > div {
    grid-template-columns: 1fr;
    gap: 4px;
  }
}
</style>
