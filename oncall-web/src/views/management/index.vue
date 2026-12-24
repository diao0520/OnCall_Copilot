<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import AlertPolicyAdmin from '@/components/management/AlertPolicyAdmin.vue'
import MenuAdmin from '@/components/management/MenuAdmin.vue'
import NotificationChannelAdmin from '@/components/management/NotificationChannelAdmin.vue'
import RoleAdmin from '@/components/management/RoleAdmin.vue'
import { formatTime } from '@/utils/presentation'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { rbacApi } from '@/api/rbac'
import type { RoleNode } from '@/api/rbac'
import { commaValues, recordKey, permissionOverride } from '@/utils/management'
import type { ManagementSection } from '@/router'
import type {
  Identity,
  ManagedRecord,
  ManagementKind,
  RuleCondition,
  PermissionOption,
} from '@/utils/management'
const props = defineProps<{ authorization: string; section: ManagementSection }>()
const emit = defineEmits<{ unauthorized: []; selectSection: [section: ManagementSection] }>()
const api = createApi(props.authorization)
const rbac = rbacApi(props.authorization)
const lifetime = new AbortController()
const identity = ref<Identity>()
const kind = ref<ManagementKind>('users')
const policy = ref<'dependency-rules' | 'maintenance-silences'>()
const permissionOptions = ref<PermissionOption[]>([])
/** RBAC 角色清单，供账号角色多选绑定使用。 */
const roleNodes = ref<RoleNode[]>([])
const selectedRoleIds = ref<string[]>([])
const bindingSaving = ref(false)
const customPermissions = ref(false)
const selectedPermissions = ref<string[]>([])
const labels: Record<ManagementKind, string> = {
  users: '身份与服务范围',
  sources: '告警来源',
  rules: '基础告警规则',
  routes: 'Owner 路由',
}
const rows = ref<ManagedRecord[]>([])
const loading = ref(false),
  saving = ref(false),
  error = ref(''),
  notice = ref('')
const editing = ref(false)
const selectedUser = ref<ManagedRecord>()
const form = reactive({
  key: '',
  expectedVersion: -1,
  displayName: '',
  enabled: true,
  role: 'ONCALL',
  services: '',
  environments: 'prod',
  password: '',
  sourceType: 'GENERIC',
  environment: 'prod',
  cluster: 'default',
  namespace: '',
  name: '',
  priority: 100,
  stopOnMatch: true,
  severity: 'SEV2',
  service: '',
  ownerId: '',
  ownerTeam: '',
})
const conditions = ref<RuleCondition[]>([{ field: 'service', operator: 'EQ', value: '' }])
/**
 * `/auth/me` 返回 Spring `getAuthorities()` 的原样字符串（`.roles()` 会加 `ROLE_` 前缀），
 * 而 `/auth/profile` 返回的是不带前缀的角色编码，两处都可能是 `ADMIN` 或 `ROLE_ADMIN`。
 * 这里统一按"去前缀后含 ADMIN"判定，避免换数据源就丢管理入口。
 */
const admin = computed(() =>
  (identity.value?.roles ?? []).some((role) => role.replace(/^ROLE_/, '') === 'ADMIN'),
)
/**
 * 配置页的写入口校验：
 * - 账号页走 RBAC 按钮权限 `system:user:add` / `system:user:edit`；
 * - 告警来源、规则、Owner 路由等页面后端只认 `scope.admin()`（`/api/v1/admin/**` 写操作），
 *   V61 也没有为它们定义按钮权限，所以这里按管理员角色判定，避免出现"有按钮但请求 403"。
 */
const writePermission = computed<string | undefined>(() => {
  if (kind.value !== 'users') return undefined
  return editing.value ? 'system:user:edit' : 'system:user:add'
})
const canWriteSection = computed(() =>
  kind.value === 'users' ? true : admin.value,
)
const roleOptions = [
  { value: 'ONCALL', label: '值班人员' },
  { value: 'ADMIN', label: '管理员' },
  { value: 'VIEWER', label: '只读用户' },
]
const sourceTypeOptions = [
  { value: 'GENERIC', label: 'Generic Webhook' },
  { value: 'SKYWALKING', label: 'SkyWalking' },
]
const environments = ['dev', 'test', 'staging', 'prod']
const severities = ['SEV1', 'SEV2', 'SEV3', 'SEV4', 'UNKNOWN']
const operators = ['EQ', 'IN', 'EXISTS', 'GT', 'GTE', 'LT', 'LTE']
const ruleFields = [
  'service',
  'source',
  'environment',
  'alertName',
  'severity',
  'cluster',
  'namespace',
  'instance',
  'status',
  'value',
  'labels.team',
]
const keyLabel = computed(() =>
  kind.value === 'users' ? '用户名' : kind.value === 'sources' ? '来源编码' : '配置 ID',
)
const keyMaxLength = computed(() => (kind.value === 'sources' ? 40 : 100))
const keyPattern = computed(() =>
  kind.value === 'sources' ? '[a-z0-9._-]+' : '[A-Za-z0-9._-]+',
)
function failed(cause: unknown) {
  if (lifetime.signal.aborted) return
  error.value = errorMessage(cause)
  if (cause instanceof ApiError && [401, 403].includes(cause.status)) {
    rows.value = []
    identity.value = undefined
    reset()
  }
  if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
}
function reset(row?: ManagedRecord) {
  editing.value = !!row
  selectedUser.value = row
  customPermissions.value = row?.permissionOverrides != null
  selectedPermissions.value = [...(row?.permissionOverrides ?? row?.permissions ?? [])]
  selectedRoleIds.value = [...(row?.roleIds ?? [])]
  Object.assign(form, {
    key: row ? recordKey(kind.value, row) : '',
    expectedVersion: row?.version ?? -1,
    displayName: row?.displayName ?? '',
    enabled: row?.enabled ?? true,
    role: row?.role ?? 'ONCALL',
    services: row?.services?.join(', ') ?? '',
    environments: row?.environments?.join(', ') ?? 'prod',
    password: '',
    sourceType: row?.sourceType ?? 'GENERIC',
    environment: row?.environment ?? 'prod',
    cluster: row?.cluster ?? 'default',
    namespace: row?.namespace ?? '',
    name: row?.name ?? '',
    priority: row?.priority ?? 100,
    stopOnMatch: row?.stopOnMatch ?? true,
    severity: row?.severity ?? 'SEV2',
    service: row?.service ?? '',
    ownerId: row?.ownerId ?? '',
    ownerTeam: row?.ownerTeam ?? '',
  })
  conditions.value = row?.conditions?.map((item) => ({ ...item })) ?? [
    { field: 'service', operator: 'EQ', value: '' },
  ]
}
async function load(next = kind.value) {
  if (saving.value) return
  policy.value = undefined
  kind.value = next
  reset()
  rows.value = []
  loading.value = true
  error.value = ''
  try {
    const result = await api.request<ManagedRecord[]>('/admin/' + next, { signal: lifetime.signal })
    if (kind.value === next) rows.value = result
  } catch (cause) {
    failed(cause)
  } finally {
    loading.value = false
  }
}
/** 账号与角色的多对多绑定：单独走 /admin/users/{name}/roles，不混进用户表单。 */
async function bindRoles() {
  if (!editing.value || bindingSaving.value || saving.value || kind.value !== 'users') return
  const username = form.key.trim()
  if (!username) return
  bindingSaving.value = true
  error.value = ''
  notice.value = ''
  try {
    await rbac.assignRoles(username, form.expectedVersion, selectedRoleIds.value)
    notice.value = '角色绑定已保存'
    bindingSaving.value = false
    await load()
  } catch (cause) {
    failed(cause)
    if (cause instanceof ApiError && cause.status === 409) error.value += '；请刷新列表后重新编辑。'
  } finally {
    bindingSaving.value = false
  }
}

async function unlockUser() {
  if (!editing.value || saving.value || kind.value !== 'users') return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await api.request('/auth/users/' + encodeURIComponent(form.key) + '/unlock', {
      method: 'POST',
      body: JSON.stringify({ expectedVersion: form.expectedVersion }),
      signal: lifetime.signal,
    })
    notice.value = '账号已解锁'
    saving.value = false
    await load()
  } catch (cause) {
    failed(cause)
  } finally {
    saving.value = false
  }
}
async function revokeSessions() {
  if (!editing.value || saving.value || kind.value !== 'users') return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await api.request('/auth/users/' + encodeURIComponent(form.key) + '/revoke', {
      method: 'POST',
      signal: lifetime.signal,
    })
    notice.value = '该账号的全部会话已撤销'
    if (form.key === identity.value?.username) emit('unauthorized')
  } catch (cause) {
    failed(cause)
  } finally {
    saving.value = false
  }
}
async function save() {
  if (saving.value || loading.value) return
  saving.value = true
  error.value = ''
  notice.value = ''
  const base = {
    expectedVersion:
      kind.value === 'routes' && form.expectedVersion === -1 ? 0 : form.expectedVersion,
    enabled: form.enabled,
  }
  const payload =
    kind.value === 'users'
      ? {
          ...base,
          displayName: form.displayName.trim(),
          role: form.role,
          permissions: permissionOverride(
            form.role,
            customPermissions.value,
            selectedPermissions.value,
          ),
          services: commaValues(form.services),
          environments: commaValues(form.environments),
          ...(form.password ? { password: form.password } : {}),
        }
      : kind.value === 'sources'
        ? {
            ...base,
            displayName: form.displayName.trim(),
            sourceType: form.sourceType,
            environment: form.environment,
            cluster: form.cluster.trim(),
            namespace: form.namespace.trim(),
          }
        : kind.value === 'rules'
          ? {
              ...base,
              name: form.name.trim(),
              priority: form.priority,
              stopOnMatch: form.stopOnMatch,
              severity: form.severity,
              conditions: conditions.value.map((item) => ({ ...item, value: item.value.trim() })),
            }
          : {
              ...base,
              service: form.service.trim(),
              environment: form.environment,
              ownerId: form.ownerId.trim(),
              ownerTeam: form.ownerTeam.trim(),
            }
  try {
    await api.request('/admin/' + kind.value + '/' + encodeURIComponent(form.key.trim()), {
      method: 'PUT',
      body: JSON.stringify(payload),
      signal: lifetime.signal,
    })
    form.password = ''
    notice.value = '配置已保存'
    saving.value = false
    await load()
  } catch (cause) {
    failed(cause)
    if (cause instanceof ApiError && cause.status === 409) error.value += '；请刷新列表后重新编辑。'
  } finally {
    saving.value = false
  }
}
onMounted(async () => {
  try {
    identity.value = await api.request<Identity>('/auth/me', { signal: lifetime.signal })
    if (admin.value) {
      permissionOptions.value = await api.request<PermissionOption[]>('/admin/permissions', {
        signal: lifetime.signal,
      })
      if (props.section === 'notification-channels') return
      if (props.section === 'dependency-rules' || props.section === 'maintenance-silences') {
        policy.value = props.section
        return
      }
      // 角色页与菜单页由各自组件独立加载，这里只负责传统配置页。
      if (props.section === 'roles' || props.section === 'menus') return
      // 账号页要展示角色多选，先取回可绑定的角色清单。
      if (props.section === 'users') roleNodes.value = await rbac.roles(lifetime.signal)
      await load(props.section)
    }
  } catch (cause) {
    failed(cause)
  }
})
onUnmounted(() => {
  lifetime.abort()
  form.password = ''
})
</script>
<template>
  <main class="content management">
    <section class="page-heading">
      <div>
        <h1>业务管理</h1>
        <p>维护身份权限、告警接入和事件负责人。</p>
      </div>
    </section>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
    <el-alert v-if="notice" role="status" type="success" :title="notice" :closable="false" show-icon />
    <el-card v-if="identity" class="identity" shadow="never">
      <el-space>
        <strong>{{ identity.username }}</strong>
        <el-tag type="info" effect="plain">{{ identity.roles.join(' / ') }}</el-tag>
      </el-space>
      <p>
        服务范围：{{ identity.services?.join('、') || (admin ? '全部服务' : '暂无') }}；环境：{{
          identity.environments?.join('、') || (admin ? '全部环境' : '暂无')
        }}
      </p>
      <p>操作权限：{{ identity.permissions?.join('、') || '只读（无写入权限）' }}</p>
    </el-card>
    <template v-if="admin">
      <nav class="management-tabs" aria-label="业务管理分类">
        <el-button
          :aria-pressed="section === 'roles'"
          :class="{ active: section === 'roles' }"
          @click="emit('selectSection', 'roles')"
        >
          角色
        </el-button>
        <el-button
          :aria-pressed="section === 'menus'"
          :class="{ active: section === 'menus' }"
          @click="emit('selectSection', 'menus')"
        >
          菜单与权限
        </el-button>
        <el-button
          v-for="(label, key) in labels"
          :key="key"
          :class="{ active: !policy && section === key }"
          :disabled="saving || loading"
          @click="emit('selectSection', key)"
        >
          {{ label }}
        </el-button>
        <el-button
          :aria-pressed="policy === 'dependency-rules'"
          :class="{ active: policy === 'dependency-rules' }"
          :disabled="saving || loading"
          @click="emit('selectSection', 'dependency-rules')"
        >
          依赖规则
        </el-button>
        <el-button
          :aria-pressed="policy === 'maintenance-silences'"
          :class="{ active: policy === 'maintenance-silences' }"
          :disabled="saving || loading"
          @click="emit('selectSection', 'maintenance-silences')"
        >
          维护静默
        </el-button>
        <el-button
          :aria-pressed="section === 'notification-channels'"
          :class="{ active: section === 'notification-channels' }"
          @click="emit('selectSection', 'notification-channels')"
        >
          通知通道
        </el-button>
      </nav>
      <NotificationChannelAdmin
        v-if="section === 'notification-channels'"
        :authorization="authorization"
        @unauthorized="emit('unauthorized')"
      />
      <RoleAdmin
        v-else-if="section === 'roles'"
        :authorization="authorization"
        @unauthorized="emit('unauthorized')"
      />
      <MenuAdmin
        v-else-if="section === 'menus'"
        :authorization="authorization"
        @unauthorized="emit('unauthorized')"
      />
      <AlertPolicyAdmin
        v-else-if="policy"
        :key="policy"
        :authorization="authorization"
        :kind="policy"
        @unauthorized="emit('unauthorized')"
      />
      <div v-else class="management-grid">
        <section class="management-list">
          <header>
            <h2>{{ labels[kind] }}</h2>
            <el-button :disabled="loading || saving" @click="load()">刷新</el-button>
          </header>
          <div v-if="loading" class="state-block"><el-skeleton :rows="2" animated /></div>
          <el-empty v-else-if="!rows.length" description="暂无配置" :image-size="56" />
          <el-space v-else direction="vertical" fill class="record-list">
            <el-button
              v-for="row in rows"
              :key="recordKey(kind, row)"
              class="record"
              :disabled="saving"
              @click="reset(row)"
            >
              <span class="record-title">{{
                row.displayName || row.name || recordKey(kind, row)
              }}</span>
              <span class="record-meta"
                >{{ recordKey(kind, row) }} · {{ row.enabled ? '已启用' : '已停用' }} · v{{
                  row.version
                }}</span
              >
            </el-button>
          </el-space>
          <el-button
            v-if="canWriteSection"
            v-permission="writePermission"
            :disabled="saving"
            @click="reset()"
          >
            新建配置
          </el-button>
        </section>
        <el-form class="management-form" label-position="top" @submit.prevent="save">
          <h2>{{ editing ? '编辑配置' : '新建配置' }}</h2>
          <el-form-item :label="keyLabel">
            <el-input
              v-model="form.key"
              :maxlength="keyMaxLength"
              :disabled="editing || saving"
              :pattern="keyPattern"
            />
          </el-form-item>
          <el-form-item v-if="kind === 'users' || kind === 'sources'" label="显示名称">
            <el-input v-model="form.displayName" maxlength="100" />
          </el-form-item>
          <template v-if="kind === 'users'">
            <el-form-item label="角色">
              <el-select v-model="form.role">
                <el-option
                  v-for="option in roleOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
            </el-form-item>
            <el-card shadow="never" class="permission-card">
              <template #header>角色绑定（RBAC 多对多）</template>
              <el-select
                v-model="selectedRoleIds"
                multiple
                collapse-tags
                collapse-tags-tooltip
                clearable
                aria-label="绑定角色"
                placeholder="选择该账号拥有的角色"
                :disabled="!editing || saving || bindingSaving"
              >
                <el-option
                  v-for="role in roleNodes"
                  :key="role.id"
                  :label="role.name + '（' + role.code + '）'"
                  :value="role.id"
                />
              </el-select>
              <el-space wrap class="binding-actions">
                <el-button
                  v-permission="'system:user:edit'"
                  type="primary"
                  plain
                  :disabled="!editing || saving || bindingSaving"
                  :loading="bindingSaving"
                  @click="bindRoles"
                >
                  保存角色绑定
                </el-button>
              </el-space>
              <p class="muted">
                角色决定可见菜单与按钮权限；「角色」字段保留用于兼容旧单角色配置，多角色授权以这里为准。{{
                  roleNodes.length ? '' : '角色清单未加载，请先确认管理员权限。'
                }}
              </p>
            </el-card>
            <el-form-item label="服务范围（英文逗号分隔）">
              <el-input v-model="form.services" maxlength="2000" />
            </el-form-item>
            <el-form-item label="环境范围（英文逗号分隔）">
              <el-input v-model="form.environments" maxlength="200" placeholder="dev,test,staging,prod" />
            </el-form-item>
            <el-form-item :label="editing ? '重置密码（留空保留）' : '初始密码'">
              <el-input
                v-model="form.password"
                type="password"
                show-password
                autocomplete="new-password"
                :required="!editing"
                minlength="12"
                maxlength="256"
              />
            </el-form-item>
            <p v-if="editing && selectedUser" class="muted">
              登录失败次数：{{ selectedUser.failedLoginCount ?? 0 }}；锁定至：{{
                selectedUser.lockedUntil ? formatTime(selectedUser.lockedUntil) : '未锁定'
              }}
            </p>
            <el-space wrap>
              <el-button
                v-if="editing && selectedUser?.lockedUntil"
                v-permission="'system:user:edit'"
                :disabled="saving || loading"
                @click="unlockUser"
              >
                解锁账号
              </el-button>
              <el-button
                v-if="editing"
                v-permission="'system:user:edit'"
                :disabled="saving || loading"
                @click="revokeSessions"
              >
                撤销该账号全部会话
              </el-button>
            </el-space>
            <el-card shadow="never" class="permission-card">
              <template #header>操作权限</template>
              <el-checkbox v-model="customPermissions" :disabled="saving || form.role === 'ADMIN'">
                自定义操作权限
              </el-checkbox>
              <template v-if="customPermissions && form.role !== 'ADMIN'">
                <el-checkbox-group v-model="selectedPermissions" class="permission-list">
                  <el-checkbox
                    v-for="permission in permissionOptions"
                    :key="permission.id"
                    :value="permission.id"
                    :disabled="saving"
                  >
                    {{ permission.label }}（{{ permission.id }}）
                  </el-checkbox>
                </el-checkbox-group>
                <p v-if="!permissionOptions.length" class="muted">
                  权限目录未加载，无法配置自定义权限。
                </p>
              </template>
            </el-card>
            <p class="muted">
              {{
                form.role === 'ADMIN'
                  ? '管理员拥有全部操作权限。'
                  : customPermissions
                    ? '仅授予勾选的权限；全部取消表示只读。'
                    : '使用角色默认权限：值班人员可处理事件，审批和指派需要单独授权；只读用户无写入权限。'
              }}数据访问仍受服务和环境范围限制。
            </p>
          </template>
          <template v-if="kind === 'sources'">
            <el-form-item label="接入协议">
              <el-select v-model="form.sourceType">
                <el-option
                  v-for="option in sourceTypeOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="集群">
              <el-input v-model="form.cluster" maxlength="100" />
            </el-form-item>
            <el-form-item label="命名空间">
              <el-input v-model="form.namespace" maxlength="100" />
            </el-form-item>
            <p class="muted">Webhook 路径：/api/v1/alerts/webhook/{{ form.key || '来源编码' }}</p>
          </template>
          <el-form-item v-if="kind === 'sources' || kind === 'routes'" label="环境">
            <el-select v-model="form.environment">
              <el-option v-for="env in environments" :key="env" :label="env" :value="env" />
            </el-select>
          </el-form-item>
          <template v-if="kind === 'routes'">
            <el-form-item label="服务">
              <el-input v-model="form.service" maxlength="120" />
            </el-form-item>
            <el-form-item label="Owner 用户名">
              <el-input v-model="form.ownerId" maxlength="100" />
            </el-form-item>
            <el-form-item label="Owner 团队">
              <el-input v-model="form.ownerTeam" maxlength="100" />
            </el-form-item>
          </template>
          <template v-if="kind === 'rules'">
            <el-form-item label="规则名称">
              <el-input v-model="form.name" maxlength="160" />
            </el-form-item>
            <el-form-item label="优先级（数值越小越先匹配）">
              <el-input-number v-model="form.priority" :min="0" :max="1000000" controls-position="right" />
            </el-form-item>
            <el-form-item label="匹配后严重程度">
              <el-select v-model="form.severity">
                <el-option v-for="sev in severities" :key="sev" :label="sev" :value="sev" />
              </el-select>
            </el-form-item>
            <el-card shadow="never" class="condition-card">
              <template #header>匹配条件（全部满足）</template>
              <div v-for="(condition, index) in conditions" :key="index" class="condition">
                <el-form-item label="字段">
                  <el-select
                    v-model="condition.field"
                    filterable
                    allow-create
                    default-first-option
                    aria-label="字段"
                    placeholder="service / value / labels.team"
                  >
                    <el-option v-for="field in ruleFields" :key="field" :label="field" :value="field" />
                  </el-select>
                </el-form-item>
                <el-form-item label="操作符">
                  <el-select v-model="condition.operator">
                    <el-option
                      v-for="operator in operators"
                      :key="operator"
                      :label="operator"
                      :value="operator"
                    />
                  </el-select>
                </el-form-item>
                <el-form-item label="值">
                  <el-input
                    v-model="condition.value"
                    :disabled="condition.operator === 'EXISTS'"
                    maxlength="500"
                  />
                </el-form-item>
                <el-button
                  type="danger"
                  plain
                  :disabled="conditions.length <= 1"
                  @click="conditions.splice(index, 1)"
                >
                  删除条件
                </el-button>
              </div>
              <el-button
                :disabled="conditions.length >= 20"
                @click="conditions.push({ field: 'service', operator: 'EQ', value: '' })"
              >
                添加条件
              </el-button>
              <p class="muted">IN 使用英文逗号分隔；比较操作符要求数字值。</p>
            </el-card>
            <el-form-item>
              <el-checkbox v-model="form.stopOnMatch">匹配后停止后续规则</el-checkbox>
            </el-form-item>
          </template>
          <el-form-item>
            <el-checkbox v-model="form.enabled">启用配置</el-checkbox>
          </el-form-item>
          <el-button
            v-if="canWriteSection"
            v-permission="writePermission"
            type="primary"
            native-type="submit"
            :disabled="saving || loading"
          >
            {{ saving ? '正在保存…' : '保存配置' }}
          </el-button>
        </el-form>
      </div>
    </template>
    <p v-else-if="identity" class="muted">
      当前账号可查看自己的身份与服务范围。配置维护需要管理员权限。
    </p>
  </main>
</template>
<style scoped>
.identity {
  background: var(--ui-surface);
  border: 1px solid var(--ui-line);
  padding: 16px;
  border-radius: 10px;
  margin-bottom: 20px;
}
.identity span {
  margin-left: 15px;
}
.management-tabs,
.management-list header {
  display: flex;
  gap: 12px;
  align-items: center;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.management-tabs .active {
  background: var(--ui-brand-soft);
  color: var(--ui-brand);
}
.management-grid {
  display: grid;
  grid-template-columns: minmax(220px, 1fr) minmax(300px, 2fr);
  gap: 24px;
}
.management-list,
.management-form {
  background: var(--ui-surface);
  padding: 20px;
  border: 1px solid var(--ui-line);
  border-radius: 10px;
}
.management h2 {
  font-size: 17px;
}
.management-form {
  display: grid;
  gap: 6px;
  align-content: start;
}
.state-block {
  padding: 8px 0;
}
.record-list {
  width: 100%;
  margin-bottom: 10px;
}
.record {
  display: grid;
  gap: 6px;
  width: 100%;
  text-align: left;
  border: 1px solid var(--ui-border);
  border-radius: 6px;
  background: var(--ui-fill);
  padding: 12px;
  height: auto;
  white-space: normal;
}
/* el-button 会把插槽包进一层 span，网格布局要落到这层上才生效。 */
.record :deep(> span) {
  display: grid;
  gap: 6px;
  justify-items: start;
  line-height: 1.5;
}
.record-title {
  font-weight: 600;
}
.record-meta,
.muted {
  font-size: 12px;
  color: var(--ui-muted);
  overflow-wrap: anywhere;
  font-weight: 400;
}
.permission-card,
.condition-card {
  margin-bottom: 12px;
}
.permission-list {
  display: grid;
  gap: 6px;
  margin-top: 8px;
}
.condition {
  display: grid;
  gap: 8px;
  border-bottom: 1px solid var(--ui-line);
  padding: 10px 0;
}
@media (max-width: 900px) {
  .management-grid {
    grid-template-columns: 1fr;
  }
}
</style>
