<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { silenceStatus, type DependencyRule, type MaintenanceSilence } from '@/utils/alert-policy'
import { formatTime } from '@/utils/presentation'

const props = defineProps<{
  authorization: string
  kind: 'dependency-rules' | 'maintenance-silences'
}>()
const emit = defineEmits<{ unauthorized: [] }>()
const isRules = props.kind === 'dependency-rules'
const endpoint = '/admin/' + props.kind
const api = createApi(props.authorization)
const lifetime = new AbortController()
const { signal } = lifetime
const environments = ['dev', 'test', 'staging', 'prod']
const incidentCreated = 'INCIDENT_CREATED'
const rules = ref<DependencyRule[]>([])
const silences = ref<MaintenanceSilence[]>([])
const selectedRule = ref<DependencyRule>()
const selectedSilence = ref<MaintenanceSilence>()
const cancelReason = ref('')
const loading = ref(false)
const saving = ref(false)
const ready = ref(false)
const conflict = ref(false)
const busy = computed(() => loading.value || saving.value)
const error = ref('')
const notice = ref('')
const rule = reactive({
  enabled: true,
  primaryService: '',
  primaryAlert: '',
  dependentService: '',
  dependentAlert: '',
  environment: '',
  cluster: '',
  windowSeconds: 300,
  resourceLabel: '',
  suppressCreated: false,
})
const silence = reactive({
  service: '',
  environment: '',
  cluster: '',
  alertName: '',
  startsAt: '',
  endsAt: '',
  reason: '',
})

function editRule(row?: DependencyRule): void {
  selectedRule.value = row
  Object.assign(rule, {
    enabled: row?.enabled ?? true,
    primaryService: row?.primaryService ?? '',
    primaryAlert: row?.primaryAlert ?? '',
    dependentService: row?.dependentService ?? '',
    dependentAlert: row?.dependentAlert ?? '',
    environment: row?.environment ?? '',
    cluster: row?.cluster ?? '',
    windowSeconds: row?.windowSeconds ?? 300,
    resourceLabel: row?.resourceLabel ?? '',
    suppressCreated: row?.notificationKinds.includes(incidentCreated) ?? false,
  })
}

function selectSilence(row?: MaintenanceSilence): void {
  selectedSilence.value = row
  cancelReason.value = ''
}

function report(cause: unknown): void {
  if (signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) {
    emit('unauthorized')
    return
  }
  error.value = errorMessage(cause)
  if (cause instanceof ApiError && cause.status === 403) ready.value = false
}

async function refresh(): Promise<void> {
  if (busy.value) return
  loading.value = true
  ready.value = false
  error.value = ''
  try {
    if (isRules) rules.value = await api.request<DependencyRule[]>(endpoint, { signal })
    else silences.value = await api.request<MaintenanceSilence[]>(endpoint, { signal })
    editRule()
    selectSilence()
    conflict.value = false
    ready.value = true
  } catch (cause) {
    report(cause)
  } finally {
    loading.value = false
  }
}

async function save(operation: () => Promise<void>, message: string): Promise<void> {
  if (busy.value || conflict.value || !ready.value) return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await operation()
    notice.value = message
  } catch (cause) {
    report(cause)
    if (cause instanceof ApiError && cause.status === 409) {
      conflict.value = true
      error.value += '。请刷新列表后重新选择记录。'
    }
  } finally {
    saving.value = false
  }
}

function post<T>(path: string, payload: object): Promise<T> {
  return api.request<T>(path, { method: 'POST', body: JSON.stringify(payload), signal })
}

function saveRule(): void {
  const current = selectedRule.value
  const payload = {
    ...(current && { id: current.id, expectedVersion: current.version }),
    enabled: rule.enabled,
    primaryService: rule.primaryService.trim(),
    primaryAlert: rule.primaryAlert.trim(),
    dependentService: rule.dependentService.trim(),
    dependentAlert: rule.dependentAlert.trim(),
    environment: rule.environment.trim(),
    cluster: rule.cluster.trim(),
    windowSeconds: rule.windowSeconds,
    resourceLabel: rule.resourceLabel.trim() || undefined,
    notificationKinds: rule.suppressCreated ? [incidentCreated] : [],
  }
  if (
    ![
      payload.primaryService,
      payload.primaryAlert,
      payload.dependentService,
      payload.dependentAlert,
      payload.environment,
      payload.cluster,
    ].every(Boolean) ||
    !Number.isSafeInteger(payload.windowSeconds) ||
    payload.windowSeconds < 1 ||
    payload.windowSeconds > 3600
  ) {
    error.value = '请填写服务、告警、环境和集群，并输入 1 至 3600 秒的整数时间窗。'
    return
  }
  void save(async () => {
    const row = await post<DependencyRule>(endpoint, payload)
    rules.value = current
      ? rules.value.map((item) => (item.id === row.id ? row : item))
      : [...rules.value, row]
    editRule(row)
  }, '依赖规则已保存')
}

function createSilence(): void {
  const startsAt = new Date(silence.startsAt)
  const endsAt = new Date(silence.endsAt)
  if (!(startsAt.getTime() < endsAt.getTime())) {
    error.value = '结束时间必须晚于开始时间。'
    return
  }
  const payload = {
    service: silence.service.trim(),
    environment: silence.environment.trim(),
    cluster: silence.cluster.trim(),
    alertName: silence.alertName.trim() || undefined,
    reason: silence.reason.trim(),
    startsAt: startsAt.toISOString(),
    endsAt: endsAt.toISOString(),
  }
  if (![payload.service, payload.environment, payload.cluster, payload.reason].every(Boolean)) {
    error.value = '请填写服务、环境、集群和静默原因。'
    return
  }
  void save(async () => {
    const row = await post<MaintenanceSilence>(endpoint, payload)
    silences.value = [...silences.value, row]
    Object.assign(silence, {
      service: '',
      environment: '',
      cluster: '',
      alertName: '',
      startsAt: '',
      endsAt: '',
      reason: '',
    })
  }, '维护静默已创建')
}

function cancelSilence(): void {
  const current = selectedSilence.value
  const reason = cancelReason.value.trim()
  if (!current || !reason) return
  void save(async () => {
    const row = await post<MaintenanceSilence>(
      endpoint + '/' + encodeURIComponent(current.id) + '/cancel',
      {
        reason,
        expectedVersion: current.version,
      },
    )
    silences.value = silences.value.map((item) => (item.id === row.id ? row : item))
    selectSilence()
  }, '维护静默已取消')
}

onMounted(refresh)
onUnmounted(() => lifetime.abort())
</script>

<template>
  <section :aria-label="isRules ? '依赖规则列表及编辑' : '维护静默列表及创建'">
    <el-alert v-if="error" class="policy-message" type="error" :title="error" :closable="false" show-icon />
    <el-alert
v-if="notice"
      role="status"
      class="policy-message"
      type="success"
      :title="notice"
      :closable="false"
      show-icon
    />
    <div class="policy-grid">
      <el-card shadow="never" class="policy-card">
        <template #header>
          <div class="actions">
            <h2>{{ isRules ? '依赖规则' : '维护静默' }}</h2>
            <el-button :disabled="busy" @click="refresh">刷新</el-button>
          </div>
        </template>
        <div v-if="loading" class="state-block"><el-skeleton :rows="3" animated /></div>
        <template v-if="ready">
          <template v-if="isRules">
            <p v-if="!rules.length">暂无依赖规则</p>
            <ul v-else class="policy-list">
              <li v-for="row in rules" :key="row.id">
                <strong
                  >{{ row.primaryService }} / {{ row.primaryAlert }} → {{ row.dependentService }} /
                  {{ row.dependentAlert }}</strong
                >
                <p>{{ row.environment }} / {{ row.cluster }} · {{ row.windowSeconds }} 秒</p>
                <p>
                  <el-tag :type="row.enabled ? 'success' : 'info'" size="small" effect="light">
                    {{ row.enabled ? '已启用' : '已停用' }}
                  </el-tag>
                  · 版本 {{ row.version }}
                </p>
                <p v-if="row.resourceLabel">资源标签 {{ row.resourceLabel }}</p>
                <p>{{ row.notificationKinds.length ? '抑制事件创建通知' : '无通知抑制' }}</p>
                <el-button :disabled="busy || conflict" @click="editRule(row)">编辑规则</el-button>
              </li>
            </ul>
          </template>
          <template v-else>
            <p v-if="!silences.length">暂无维护静默</p>
            <ul v-else class="policy-list">
              <li v-for="row in silences" :key="row.id">
                <strong
                  >{{ row.service }} / {{ row.environment }} / {{ row.cluster }} ·
                  {{ row.alertName || '全部告警' }}</strong
                >
                <p>
                  {{ silenceStatus(row) }} · {{ formatTime(row.startsAt) }} 至
                  {{ formatTime(row.endsAt) }}
                </p>
                <p>静默原因：{{ row.reason }}</p>
                <p v-if="row.cancelledAt">
                  取消时间：{{ formatTime(row.cancelledAt) }}
                  <span v-if="row.cancelReason"> · {{ row.cancelReason }}</span>
                </p>
                <el-form
                  v-if="selectedSilence?.id === row.id"
                  class="cancel-form"
                  label-position="top"
                  @submit.prevent="cancelSilence"
                >
                  <el-form-item label="取消原因">
                    <el-input
                      v-model="cancelReason"
                      maxlength="1500"
                      :disabled="busy || conflict"
                    />
                  </el-form-item>
                  <el-space>
                    <el-button
                      type="primary"
                      native-type="submit"
                      :disabled="busy || conflict || !cancelReason.trim()"
                    >
                      确认取消静默
                    </el-button>
                    <el-button :disabled="busy" @click="selectSilence()">返回</el-button>
                  </el-space>
                </el-form>
                <el-button
                  v-else-if="!row.cancelledAt"
                  :disabled="busy || conflict"
                  @click="selectSilence(row)"
                >
                  取消静默
                </el-button>
              </li>
            </ul>
          </template>
        </template>
      </el-card>

      <el-card v-if="isRules && ready" shadow="never" class="policy-card">
        <template #header>
          <div class="actions">
            <h2>{{ selectedRule ? '编辑依赖规则' : '新建依赖规则' }}</h2>
            <el-button
              v-if="selectedRule"
              :disabled="busy || conflict"
              @click="editRule()"
            >
              新建规则
            </el-button>
          </div>
        </template>
        <el-form label-position="top" class="policy-form" @submit.prevent="saveRule">
          <el-form-item label="主服务">
            <el-input
              v-model="rule.primaryService"
              maxlength="120"
              :disabled="busy || conflict"
            />
          </el-form-item>
          <el-form-item label="主告警">
            <el-input v-model="rule.primaryAlert" maxlength="160" :disabled="busy || conflict" />
          </el-form-item>
          <el-form-item label="依赖服务">
            <el-input
              v-model="rule.dependentService"
              maxlength="120"
              :disabled="busy || conflict"
            />
          </el-form-item>
          <el-form-item label="依赖告警">
            <el-input
              v-model="rule.dependentAlert"
              maxlength="160"
              :disabled="busy || conflict"
            />
          </el-form-item>
          <el-form-item label="环境">
            <el-select
              v-model="rule.environment"
              placeholder="请选择环境"
              :disabled="busy || conflict"
            >
              <el-option
                v-for="environment in environments"
                :key="environment"
                :label="environment"
                :value="environment"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="集群">
            <el-input v-model="rule.cluster" maxlength="100" :disabled="busy || conflict" />
          </el-form-item>
          <el-form-item label="时间窗（秒）">
            <el-input-number
              v-model="rule.windowSeconds"
              :min="1"
              :max="3600"
              :step="1"
              :disabled="busy || conflict"
            />
          </el-form-item>
          <el-form-item label="资源标签">
            <el-input v-model="rule.resourceLabel" maxlength="100" :disabled="busy || conflict" />
          </el-form-item>
          <el-form-item>
            <el-checkbox v-model="rule.suppressCreated" :disabled="busy || conflict">
              抑制事件创建通知
            </el-checkbox>
          </el-form-item>
          <el-form-item>
            <el-checkbox v-model="rule.enabled" :disabled="busy || conflict">启用规则</el-checkbox>
          </el-form-item>
          <el-button type="primary" native-type="submit" :disabled="busy || conflict">
            保存规则
          </el-button>
        </el-form>
      </el-card>

      <el-card v-else-if="ready" shadow="never" class="policy-card">
        <template #header>
          <div class="actions"><h2>新建维护静默</h2></div>
        </template>
        <el-form label-position="top" class="policy-form" @submit.prevent="createSilence">
          <el-form-item label="服务">
            <el-input v-model="silence.service" maxlength="120" :disabled="busy || conflict" />
          </el-form-item>
          <el-form-item label="环境">
            <el-select
              v-model="silence.environment"
              placeholder="请选择环境"
              :disabled="busy || conflict"
            >
              <el-option
                v-for="environment in environments"
                :key="environment"
                :label="environment"
                :value="environment"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="集群">
            <el-input v-model="silence.cluster" maxlength="100" :disabled="busy || conflict" />
          </el-form-item>
          <el-form-item label="告警名称（留空匹配全部）">
            <el-input v-model="silence.alertName" maxlength="160" :disabled="busy || conflict" />
          </el-form-item>
          <el-form-item label="开始时间（本地时间）">
            <el-date-picker
              v-model="silence.startsAt"
              type="datetime"
              value-format="YYYY-MM-DDTHH:mm:ss"
              :disabled="busy || conflict"
            />
          </el-form-item>
          <el-form-item label="结束时间（本地时间）">
            <el-date-picker
              v-model="silence.endsAt"
              type="datetime"
              value-format="YYYY-MM-DDTHH:mm:ss"
              :disabled="busy || conflict"
            />
          </el-form-item>
          <el-form-item label="静默原因">
            <el-input
              v-model="silence.reason"
              type="textarea"
              :rows="3"
              maxlength="1500"
              :disabled="busy || conflict"
            />
          </el-form-item>
          <el-button type="primary" native-type="submit" :disabled="busy || conflict">
            创建静默
          </el-button>
        </el-form>
      </el-card>
    </div>
  </section>
</template>

<style scoped>
.policy-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 24px;
}
.policy-card {
  min-width: 0;
  overflow-wrap: anywhere;
}
.policy-message {
  margin-bottom: 12px;
}
.actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
}
.actions h2 {
  margin: 0;
  font-size: 17px;
}
.policy-list {
  display: grid;
  gap: 10px;
  padding: 0;
  margin: 0;
  list-style: none;
}
.policy-list li {
  border: 1px solid var(--ui-line);
  border-radius: 6px;
  padding: 12px;
}
.policy-list li p {
  margin: 6px 0;
}
.cancel-form {
  margin-top: 8px;
}
.policy-form {
  display: grid;
  gap: 2px;
}
.state-block {
  padding: 8px 0;
}
@media (max-width: 900px) {
  .policy-grid {
    grid-template-columns: 1fr;
  }
}
</style>
