<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ApiError } from '@/api/client'
import { createTicketCommand } from '@/api/tickets'
import type { TicketCommand, WorkOrder } from '@/api/tickets'
import type { Incident } from '@/types'
import { formatTime } from '@/utils/presentation'
import {
  createRecoveryLoader,
  recoveryErrorMessage,
  recoveryResultLabel,
  recoveryStatusLabel,
  canVerifyOrder,
  latestUsablePass,
  recoveryLocalTime,
} from '@/api/recovery'
import type { RecoveryCheck, RecoveryRule, RecoveryState } from '@/api/recovery'
const metricUnits: Record<string, string> = {
  HEAP_USED_BYTES: 'bytes',
  THREAD_COUNT: 'threads',
  PROCESS_CPU_LOAD: 'ratio',
  HTTP_REQUEST_RATE: 'requests/s',
  HTTP_ERROR_RATIO: 'ratio',
  HTTP_P99_LATENCY_MS: 'ms',
}

const props = defineProps<{
  incident: Incident
  order: WorkOrder
  authorization: string
  canManage: boolean
}>()
const emit = defineEmits<{ updated: []; denied: [cause: ApiError] }>()
let lifetime = new AbortController(),
  generation = 0
const state = ref<RecoveryState>({ loading: false, rules: [], checks: [], error: '' })
const selected = ref<RecoveryCheck>(),
  saving = ref(false),
  error = ref(''),
  notice = ref(''),
  ruleId = ref('')
const now = ref(Date.now()),
  showRules = ref(false),
  editing = ref<RecoveryRule>()
const name = ref(''),
  selector = ref('HEAP_USED_BYTES'),
  unit = ref('bytes'),
  comparator = ref('LTE'),
  threshold = ref(1000000000)
const windowSeconds = ref(300),
  intervalSeconds = ref(30),
  minCoverage = ref(0.9),
  maxAge = ref(60),
  validSeconds = ref(300),
  enabled = ref(true)
const reason = ref(''),
  impact = ref(''),
  resolvedAt = ref('')
const commands = new Map<string, TicketCommand<unknown>>()
let polling = false
function clear() {
  generation++
  selected.value = undefined
  state.value = { loading: false, rules: [], checks: [], error: '' }
  commands.clear()
  reason.value = ''
  impact.value = ''
  resolvedAt.value = ''
  error.value = ''
  notice.value = ''
  name.value = ''
  editing.value = undefined
}
function denied(e: ApiError) {
  lifetime.abort()
  clear()
  error.value = recoveryErrorMessage(e)
  emit('denied', e)
}
function handle(e: unknown) {
  if (lifetime.signal.aborted) return
  if (e instanceof ApiError && [401, 403, 404].includes(e.status)) denied(e)
  else error.value = recoveryErrorMessage(e)
}
let loader = createRecoveryLoader(
  props.authorization,
  (s) => {
    state.value = s
  },
  denied,
)
async function refresh() {
  const signal = lifetime.signal,
    current = generation
  const old = selected.value?.checkId
  selected.value = undefined
  await loader.load(props.order.workOrderId, props.order.service, props.order.environment, signal)
  if (signal.aborted || current !== generation) return
  selected.value = state.value.checks.find((c) => c.checkId === old) ?? state.value.checks[0]
  if (!state.value.rules.some((r) => r.ruleId === ruleId.value))
    ruleId.value = state.value.rules.find((r) => r.enabled)?.ruleId ?? ''
}
const clock = setInterval(() => {
  now.value = Date.now()
  if (
    !polling &&
    !state.value.loading &&
    state.value.checks.some((c) => ['QUEUED', 'RUNNING'].includes(c.status))
  ) {
    polling = true
    void refresh().finally(() => {
      polling = false
    })
  }
}, 3000)
watch(
  () => selected.value?.checkId,
  () => {
    if (selected.value) resolvedAt.value = recoveryLocalTime(selected.value.windowEnd)
  },
)
const pass = computed(() =>
  selected.value?.checkId === latestUsablePass(state.value.checks, now.value)?.checkId
    ? selected.value
    : undefined,
)
const selectedRule = computed(() => state.value.rules.find((r) => r.ruleId === ruleId.value))
const enoughWindow = computed(() =>
  !props.order.performedAt || !selectedRule.value
    ? false
    : Date.parse(props.order.performedAt) + selectedRule.value.windowSeconds * 1000 <= now.value,
)
const active = computed(() =>
  state.value.checks.some((c) => ['QUEUED', 'RUNNING'].includes(c.status)),
)
const canStart = computed(
  () =>
    canVerifyOrder(props.order.status, props.incident.status) &&
    !!selectedRule.value?.enabled &&
    !active.value &&
    enoughWindow.value,
)
async function send<T>(path: string, payload: unknown): Promise<T | undefined> {
  if (saving.value) return
  const signal = lifetime.signal,
    current = generation
  saving.value = true
  error.value = ''
  notice.value = ''
  const key = path + '\n' + JSON.stringify(payload)
  let command = commands.get(key)
  if (!command) {
    command = createTicketCommand(props.authorization, path, payload)
    commands.set(key, command)
  }
  try {
    const result = await command.send(signal)
    if (signal.aborted || current !== generation) return
    commands.delete(key)
    return result as T
  } catch (e) {
    if (!signal.aborted && current === generation) handle(e)
  } finally {
    if (!signal.aborted && current === generation) saving.value = false
  }
}
async function start() {
  if (!canStart.value) return
  const signal = lifetime.signal,
    current = generation
  const result = await send<RecoveryCheck>(
    '/work-orders/' + encodeURIComponent(props.order.workOrderId) + '/recovery-checks',
    { ruleId: ruleId.value, expectedWorkOrderVersion: props.order.version },
  )
  if (result && !signal.aborted && current === generation) {
    await refresh()
    if (!signal.aborted && current === generation)
      notice.value = '验证任务已创建；刷新或断连不会重新启动任务。'
  }
}
function edit(rule?: RecoveryRule) {
  editing.value = rule
  name.value = rule?.name ?? ''
  selector.value = rule?.selector ?? 'HEAP_USED_BYTES'
  unit.value = rule?.unit ?? 'bytes'
  comparator.value = rule?.comparator ?? 'LTE'
  threshold.value = rule?.threshold ?? 1000000000
  windowSeconds.value = rule?.windowSeconds ?? 300
  intervalSeconds.value = rule?.sampleIntervalSeconds ?? 30
  minCoverage.value = rule?.minCoverage ?? 0.9
  maxAge.value = rule?.maxSampleAgeSeconds ?? 60
  validSeconds.value = rule?.validSeconds ?? 300
  enabled.value = rule?.enabled ?? true
  showRules.value = true
}
async function saveRule() {
  const signal = lifetime.signal,
    current = generation
  const result = await send<RecoveryRule>('/recovery-rules', {
    ruleId: editing.value?.ruleId ?? null,
    expectedVersion: editing.value?.version ?? 0,
    name: name.value.trim(),
    service: props.order.service,
    environment: props.order.environment,
    selector: selector.value,
    unit: unit.value.trim(),
    comparator: comparator.value,
    threshold: threshold.value,
    windowSeconds: windowSeconds.value,
    sampleIntervalSeconds: intervalSeconds.value,
    minCoverage: minCoverage.value,
    maxSampleAgeSeconds: maxAge.value,
    validSeconds: validSeconds.value,
    enabled: enabled.value,
  })
  if (result && !signal.aborted && current === generation) {
    await refresh()
    if (!signal.aborted && current === generation) {
      notice.value = '恢复规则已保存；旧验证是否仍有效由服务端重新校验。'
      showRules.value = false
    }
  }
}
async function close(kind: 'work-orders' | 'incidents', action: 'RESOLVE' | 'CLOSE') {
  if (
    !pass.value ||
    !reason.value.trim() ||
    (action === 'RESOLVE' && (!impact.value.trim() || !resolvedAt.value))
  )
    return
  const signal = lifetime.signal,
    current = generation
  const closing = action === 'CLOSE'
  const result = await send(
    '/' +
      kind +
      '/' +
      encodeURIComponent(
        kind === 'work-orders' ? props.order.workOrderId : props.incident.incidentId,
      ) +
      '/recovery-actions',
    {
      action,
      expectedVersion: kind === 'work-orders' ? props.order.version : props.incident.version,
      checkId: pass.value.checkId,
      reason: reason.value.trim(),
      customerImpact: closing ? '保留恢复时已确认的客户影响' : impact.value.trim(),
      resolvedAt: closing ? pass.value.windowEnd : new Date(resolvedAt.value).toISOString(),
    },
  )
  if (result && !signal.aborted && current === generation) {
    notice.value = '恢复状态已按服务端约束更新。'
    emit('updated')
    await refresh()
  }
}
watch(
  [() => props.order.workOrderId, () => props.authorization],
  () => {
    lifetime.abort()
    lifetime = new AbortController()
    loader.dispose()
    clear()
    saving.value = false
    ruleId.value = ''
    loader = createRecoveryLoader(
      props.authorization,
      (s) => {
        state.value = s
      },
      denied,
    )
    void refresh()
  },
  { immediate: true },
)
watch([() => props.order.version, () => props.incident.version], () => {
  void refresh()
})
onUnmounted(() => {
  lifetime.abort()
  loader.dispose()
  clearInterval(clock)
  generation++
  commands.clear()
})
</script>

<template>
  <section class="recovery-panel" aria-label="恢复验证与关闭">
    <header>
      <h4>恢复验证与关闭</h4>
      <el-button text class="text-button" :disabled="state.loading || saving" @click="refresh">
        刷新恢复验证
      </el-button>
    </header>
    <p class="muted">
      连续观测通过才可恢复。未知、失效或过期的验证不能用于关闭；当前健康UP不代表历史窗口恢复。重新验证不会修改已确认处置与恢复事实。
    </p>
    <el-alert
      v-if="error || state.error"
      class="error-message"
      type="error"
      :title="error || state.error"
      :closable="false"
      show-icon
      role="alert"
    />
    <el-alert
      v-if="notice"
      type="success"
      :title="notice"
      :closable="false"
      show-icon
      role="status"
    />
    <template v-if="state.loading">
      <p role="status">正在核对恢复规则和验证历史。</p>
      <el-skeleton :rows="3" animated />
    </template>
    <template v-else-if="!state.error">
      <div class="rule-row">
        <label
          >恢复规则<el-select v-model="ruleId" placeholder="选择恢复规则" clearable>
            <el-option
              v-for="rule in state.rules"
              :key="rule.ruleId"
              :label="rule.name + ' · 版本' + rule.version + (rule.enabled ? '' : ' · 已停用')"
              :value="rule.ruleId"
            />
          </el-select></label
        ><el-button v-if="canManage" @click="edit()">登记恢复规则</el-button
        ><el-button v-if="canManage && selectedRule" @click="edit(selectedRule)"
          >修订所选规则</el-button
        >
      </div>
      <p v-if="selectedRule" class="muted">
        {{ selectedRule.selector }} {{ selectedRule.comparator === 'LTE' ? '≤' : '≥' }}
        {{ selectedRule.threshold }} {{ selectedRule.unit }}；连续{{
          selectedRule.windowSeconds
        }}秒，每{{ selectedRule.sampleIntervalSeconds }}秒采样，覆盖率至少{{
          Math.round(selectedRule.minCoverage * 100)
        }}%。
      </p>
      <p v-if="!canVerifyOrder(order.status, incident.status)" class="muted">
        工单需已有实际处置，且事件尚未关闭，才能开始或重新验证。
      </p>
      <p v-else-if="selectedRule && !enoughWindow" class="muted">
        实际处置后的连续观察窗口尚未覆盖，请等待窗口完整后验证。
      </p>
      <el-button type="primary" :disabled="saving || !canStart" @click="start"
        >开始恢复验证</el-button
      >
      <el-form
        v-if="canManage && showRules"
        class="recovery-form"
        label-position="top"
        @submit.prevent="saveRule"
      >
        <h5>版本化恢复规则</h5>
        <el-form-item label="规则名称">
          <el-input v-model="name" required maxlength="200" />
        </el-form-item>
        <div class="grid">
          <el-form-item label="受控指标">
            <el-select v-model="selector" @change="unit = metricUnits[selector] ?? ''">
              <el-option label="HEAP_USED_BYTES" value="HEAP_USED_BYTES" />
              <el-option label="THREAD_COUNT" value="THREAD_COUNT" />
              <el-option label="PROCESS_CPU_LOAD" value="PROCESS_CPU_LOAD" />
              <el-option label="HTTP 请求速率（次/秒）" value="HTTP_REQUEST_RATE" />
              <el-option label="HTTP 5xx 错误率（0～1）" value="HTTP_ERROR_RATIO" />
              <el-option label="HTTP P99 时延（毫秒）" value="HTTP_P99_LATENCY_MS" />
            </el-select>
          </el-form-item>
          <el-form-item label="指标单位">
            <el-input v-model="unit" required maxlength="30" />
          </el-form-item>
          <el-form-item label="比较方式">
            <el-select v-model="comparator">
              <el-option label="不高于阈值" value="LTE" />
              <el-option label="不低于阈值" value="GTE" />
            </el-select>
          </el-form-item>
          <el-form-item label="阈值">
            <el-input-number v-model="threshold" required />
          </el-form-item>
          <el-form-item label="连续窗口（秒）">
            <el-input-number v-model="windowSeconds" :min="30" :max="1800" required />
          </el-form-item>
          <el-form-item label="采样间隔（秒）">
            <el-input-number v-model="intervalSeconds" :min="5" required />
          </el-form-item>
          <el-form-item label="最低覆盖率">
            <el-input-number v-model="minCoverage" :min="0.8" :max="1" :step="0.01" required />
          </el-form-item>
          <el-form-item label="最大样本年龄（秒）">
            <el-input-number v-model="maxAge" :min="5" required />
          </el-form-item>
          <el-form-item label="验证有效期（秒）">
            <el-input-number v-model="validSeconds" :min="30" required />
          </el-form-item>
        </div>
        <el-checkbox v-model="enabled" class="check-label"
          >允许新的验证任务使用此规则</el-checkbox
        ><el-button type="primary" :disabled="saving" native-type="submit"
          >保存恢复规则</el-button
        >
      </el-form>
      <h5>验证历史</h5>
      <el-empty
        v-if="!state.checks.length"
        description="暂无恢复验证，刷新不会创建新任务。"
        :image-size="64"
      />
      <el-button
        v-for="check in state.checks"
        :key="check.checkId"
        class="check-record"
        @click="selected = check"
      >
        <strong
          >{{ recoveryStatusLabel(check.status) }} · {{ recoveryResultLabel(check.result) }}</strong
        ><small>{{ formatTime(check.createdAt) }}{{ check.current ? '' : ' · 已失效' }}</small>
      </el-button>
      <article v-if="selected" class="check-detail" aria-label="恢复验证结果">
        <h5>{{ recoveryResultLabel(selected.result) }}</h5>
        <p>{{ recoveryStatusLabel(selected.status) }} · 规则版本{{ selected.ruleVersion }}</p>
        <p class="muted">
          查询窗口：{{ formatTime(selected.windowStart) }} → {{ formatTime(selected.windowEnd) }}
        </p>
        <p class="muted">
          验证有效至：{{ formatTime(selected.validUntil) }} ·
          {{ selected.current ? '当前记录' : '已失效，请重新验证' }}
        </p>
        <p v-if="selected.errorCode" role="alert">
          {{ recoveryErrorMessage({ code: selected.errorCode }) }}
        </p>
        <p v-if="selected.result === 'UNKNOWN'" class="muted">
          缺失、过期或来源不充分的观测无法证明恢复。
        </p>
        <el-timeline>
          <el-timeline-item
            v-for="(observation, index) in selected.observations"
            :key="index"
            :timestamp="formatTime(observation.observedAt)"
          >
            {{ observation.name }}：{{ observation.value }} {{ observation.unit }} ·
            {{ observation.origin }}
          </el-timeline-item>
        </el-timeline>
        <p v-if="!pass" class="muted">
          尚无有效的当前PASS，普通恢复和关闭不可用。人工例外关闭尚未开放。
        </p>
        <el-form v-if="pass" class="recovery-form" label-position="top" @submit.prevent>
          <h5>确认恢复与关闭</h5>
          <p class="muted">
            关闭沿用恢复时已确认的客户影响与时间，不改写历史事实；关闭只需填写操作说明。
          </p>
          <el-form-item label="处置总结 / 操作说明">
            <el-input
              v-model="reason"
              type="textarea"
              :rows="2"
              maxlength="1500"
              show-word-limit
              required
            />
          </el-form-item>
          <el-form-item label="客户影响说明">
            <el-input
              v-model="impact"
              type="textarea"
              :rows="2"
              maxlength="1500"
              show-word-limit
              required
            />
          </el-form-item>
          <el-form-item label="确认恢复时间">
            <el-date-picker
              v-model="resolvedAt"
              type="datetime"
              format="YYYY-MM-DDTHH:mm:ss"
              value-format="YYYY-MM-DDTHH:mm:ss"
              required
            />
          </el-form-item>
          <div class="buttons">
            <el-button
              v-if="order.status === 'WAITING_VERIFY'"
              type="primary"
              :disabled="saving || !reason.trim() || !impact.trim() || !resolvedAt"
              @click="close('work-orders', 'RESOLVE')"
            >
              标记工单恢复</el-button
            ><el-button
              v-if="order.status === 'RESOLVED'"
              type="danger"
              :disabled="saving || !reason.trim()"
              @click="close('work-orders', 'CLOSE')"
            >
              关闭已恢复工单</el-button
            ><el-button
              v-if="incident.status === 'MITIGATED'"
              type="primary"
              :disabled="saving || !reason.trim() || !impact.trim() || !resolvedAt"
              @click="close('incidents', 'RESOLVE')"
            >
              标记事件恢复</el-button
            ><el-button
              v-if="incident.status === 'RESOLVED'"
              type="danger"
              :disabled="saving || !reason.trim()"
              @click="close('incidents', 'CLOSE')"
            >
              关闭已恢复事件
            </el-button>
          </div>
          <p class="muted">服务端将再次检查告警、所有关联工单、目标版本与验证有效期。</p>
        </el-form>
      </article>
    </template>
  </section>
</template>
<style scoped>
.recovery-panel {
  margin-top: 20px;
  padding-top: 18px;
  border-top: 1px solid var(--ui-line);
  overflow-wrap: anywhere;
}
header,
.rule-row,
.buttons {
  display: flex;
  gap: 10px;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
}
h4 {
  font-size: 15px;
}
h5 {
  font-size: 13px;
  margin: 14px 0;
}
.muted,
small {
  color: var(--ui-muted);
  font-size: 12px;
  line-height: 1.8;
}
.rule-row label,
.recovery-form label {
  display: grid;
  gap: 6px;
  font-size: 12px;
}
.recovery-form {
  display: grid;
  gap: 12px;
  padding: 14px;
  border: 1px solid var(--ui-line);
  border-radius: 8px;
  background: var(--ui-fill);
  margin: 16px 0;
}
.grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
input,
select,
textarea {
  width: 100%;
  box-sizing: border-box;
  padding: 9px;
  border: 1px solid var(--ui-border);
  border-radius: 6px;
  background: var(--ui-surface);
  color: var(--ui-text);
  font: inherit;
}
.check-label {
  display: flex !important;
  align-items: center;
}
.check-label input {
  width: auto;
}
.check-record {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  text-align: left;
  gap: 6px;
  width: 100%;
  height: auto;
  white-space: normal;
  padding: 12px;
  background: var(--ui-surface);
  border: 1px solid var(--ui-border);
  border-radius: 8px;
  margin: 8px 0;
}
.check-record :deep(span) {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  width: 100%;
  white-space: normal;
}
.check-detail {
  margin-top: 14px;
}
.check-detail li {
  margin: 8px 0;
  font-size: 12px;
}
@media (max-width: 600px) {
  .grid {
    grid-template-columns: 1fr;
  }
}
</style>
