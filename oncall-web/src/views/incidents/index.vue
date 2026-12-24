<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import { useMediaQuery } from '@vueuse/core'
import { storeToRefs } from 'pinia'
import { useRoute, useRouter } from 'vue-router'
import IncidentDrawer from '@/components/incident/IncidentDrawer.vue'
import { formatTime, statusLabels } from '@/utils/presentation'
import { ackSlaState, ackSlaTagType } from '@/utils/incident-sla'
import type { Incident, IncidentFilters } from '@/types'
import { useSessionStore } from '@/stores/session'
import { useIncidentStore } from '@/stores/incidents'
import { useAuthStore } from '@/stores/auth'
import { usePermissionStore } from '@/stores/permission'
import { parseIncidentPanel } from '@/router'
import { emptyIncidentFilters, routeLocation } from '@/router'
import type { IncidentPanel } from '@/router'
import { createApi } from '@/api/client'

const route = useRoute()
const router = useRouter()

const session = useSessionStore()
const { authorization } = storeToRefs(session)
const incidentStore = useIncidentStore()
const { applied, criticalCount, error, filters, incidents, investigatingCount, lastUpdated, loading, openCount, page, total } =
  storeToRefs(incidentStore)
const { load, loadFromFilters, setUnauthorizedHandler } = incidentStore
const auth = useAuthStore()
const permission = usePermissionStore()
const now = ref(Date.now())
const useCards = useMediaQuery('(max-width: 760px)')
const filtersExpanded = ref(false)
const filterCount = computed(() =>
  Object.entries(applied.value).filter(([key, value]) => key !== 'page' && key !== 'size' && Boolean(value)).length,
)
const cardRows = computed(() =>
  useCards.value ? incidents.value.map((row) => ({ row, sla: rowSla(row) })) : [],
)
let clock: number | undefined
/** el-table 插槽行为通用 DefaultRow，这里收敛为事件结构后交给纯函数计算倒计时。 */
function rowSla(row: unknown) {
  return ackSlaState(row as Incident, now.value)
}

const selectedId = computed(() => (route.params.id as string | undefined) || undefined)
const panel = computed<IncidentPanel>(() => parseIncidentPanel(route.params.panel))
const workOrderId = computed(() => (route.query.workOrder as string | undefined) || undefined)

const statusOptions = computed(() => [
  { value: '', label: '全部状态' },
  ...Object.entries(statusLabels).map(([value, label]) => ({ value, label })),
])
const environmentOptions = [
  { value: '', label: '全部环境' },
  { value: 'prod', label: '生产 · prod' },
  { value: 'staging', label: '预发 · staging' },
  { value: 'test', label: '测试 · test' },
  { value: 'dev', label: '开发 · dev' },
]
const severityOptions = [
  { value: '', label: '全部严重性' },
  { value: 'SEV1', label: 'SEV1 · 致命' },
  { value: 'SEV2', label: 'SEV2 · 严重' },
  { value: 'SEV3', label: 'SEV3 · 一般' },
]
/** 来源下拉按管理端登记的告警来源填充，失败时只保留“全部来源”。 */
const sourceOptions = ref<{ value: string; label: string }[]>([{ value: '', label: '全部来源' }])
async function loadSourceOptions(): Promise<void> {
  // 来源台账只有管理员可读，非管理员直接保留“全部来源”。
  if (!permission.isAdmin) return
  try {
    const data = await createApi(session.authorization).request<
      { code: string; enabled: boolean }[]
    >('/admin/sources')
    sourceOptions.value = [
      { value: '', label: '全部来源' },
      ...data.map((item) => ({
        value: item.code,
        label: item.enabled ? item.code : item.code + ' · 已停用',
      })),
    ]
  } catch {
    sourceOptions.value = [{ value: '', label: '全部来源' }]
  }
}
const assigneeText = computed({
  get: () => filters.value.assigneeId,
  set: (value: string) => {
    filters.value.assigneeId = value
    if (value.trim()) filters.value.unassigned = false
  },
})

type TagTone = 'success' | 'warning' | 'danger' | 'primary' | 'info'
const severityTones: Record<string, TagTone> = { SEV1: 'danger', SEV2: 'warning', SEV3: 'primary' }
const statusTones: Record<string, TagTone> = {
  RESOLVED: 'success',
  CLOSED: 'success',
  MITIGATED: 'primary',
  INVESTIGATING: 'warning',
  ACKNOWLEDGED: 'warning',
}
function severityTone(value: string): TagTone {
  return severityTones[value] ?? 'info'
}
function statusTone(value: string): TagTone {
  return statusTones[value] ?? 'info'
}
function statusText(value: string): string {
  return statusLabels[value as keyof typeof statusLabels] ?? value
}

/** 把地址栏里的筛选条件读出来，作为进入页面时的初始查询。 */
function locationFilters(): IncidentFilters {
  const value = (key: string) => (route.query[key] as string | undefined) ?? ''
  return {
    page: Math.max(1, Number(route.query.page ?? 1) || 1),
    size: 20,
    status: value('status').slice(0, 24),
    environment: value('environment').slice(0, 20),
    service: value('service').slice(0, 120),
    severity: value('severity').slice(0, 8),
    assigneeId: value('assigneeId').slice(0, 100),
    unassigned: route.query.unassigned === 'true',
    source: value('source').slice(0, 40),
    from: value('from').slice(0, 40),
    to: value('to').slice(0, 40),
  }
}

/** 提交筛选：先按表单查询，再把条件写回地址栏，便于分享与刷新复现。 */
async function submitFilters(): Promise<void> {
  await load(1, true)
  await router.replace(
    routeLocation({ kind: 'incidents', id: selectedId.value, panel: panel.value, filters: applied.value }),
  )
}

/** 清空九项筛选并回到第一页。 */
async function resetFilters(): Promise<void> {
  incidentStore.applyFilters({ ...emptyIncidentFilters })
  await load(1, true)
  await router.replace(
    routeLocation({ kind: 'incidents', id: selectedId.value, panel: panel.value, filters: applied.value }),
  )
}

async function openIncident(id?: string): Promise<void> {
  await router.push(
    routeLocation({
      kind: 'incidents',
      id,
      panel: 'timeline',
      filters: applied.value,
    }),
  )
}

async function selectPanel(next: IncidentPanel): Promise<void> {
  if (!selectedId.value) return
  await router.push(
    routeLocation({
      kind: 'incidents',
      id: selectedId.value,
      panel: next,
      workOrderId: next === 'tickets' ? workOrderId.value : undefined,
      filters: applied.value,
    }),
  )
}

watch(
  () => route.fullPath,
  () => {
    if (!authorization.value) return
    const next = applied.value
    const incoming = locationFilters()
    if (
      incoming.page !== next.page ||
      incoming.status !== next.status ||
      incoming.environment !== next.environment ||
      incoming.service !== next.service ||
      incoming.severity !== next.severity ||
      incoming.assigneeId !== next.assigneeId ||
      incoming.unassigned !== next.unassigned ||
      incoming.source !== next.source ||
      incoming.from !== next.from ||
      incoming.to !== next.to
    ) {
      void loadFromFilters(incoming)
    }
  },
)

/** 会话失效后清空本地状态并回到登录页。 */
async function expire(): Promise<void> {
  auth.handleExpired()
  await router.replace({ name: 'login' })
}

onMounted(() => {
  setUnauthorizedHandler(() => void expire())
  clock = window.setInterval(() => {
    now.value = Date.now()
  }, 1000)
  void loadSourceOptions()
  void loadFromFilters(locationFilters())
})
onUnmounted(() => {
  if (clock !== undefined) window.clearInterval(clock)
})
</script>

<template>
  <main id="incidents" class="content">
    <section class="page-heading">
      <h1>事件工作台</h1>
      <el-button :icon="Refresh" :loading="loading" @click="load()">
        {{ loading ? '刷新中…' : '刷新事件' }}
      </el-button>
    </section>
    <section class="incident-panel" :aria-busy="loading">
      <div class="panel-heading">
        <div>
          <h2>事件列表 <span>{{ total }} 条</span></h2>
        </div>
        <el-button
          v-if="useCards"
          class="incident-filter-toggle"
          aria-controls="incident-filter-form"
          :aria-expanded="filtersExpanded"
          @click="filtersExpanded = !filtersExpanded"
        >
          {{ filtersExpanded ? '收起筛选' : '筛选条件' }}{{ filterCount ? ` · ${filterCount}` : '' }}
        </el-button>
        <span v-else-if="lastUpdated" class="updated">更新于 {{ formatTime(lastUpdated) }}</span>
      </div>
      <el-form
        v-show="!useCards || filtersExpanded"
        id="incident-filter-form"
        class="filters incident-filters"
        label-position="top"
        @submit.prevent="submitFilters"
      >
        <el-form-item label="事件状态">
          <el-select v-model="filters.status" placeholder="全部状态">
            <el-option
              v-for="option in statusOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="运行环境">
          <el-select v-model="filters.environment" placeholder="全部环境">
            <el-option
              v-for="option in environmentOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="所属服务">
          <el-input v-model="filters.service" maxlength="120" placeholder="输入服务名称" />
        </el-form-item>
        <el-form-item label="严重性">
          <el-select v-model="filters.severity" placeholder="全部严重性">
            <el-option
              v-for="option in severityOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="责任人">
          <el-input v-model="assigneeText" maxlength="100" placeholder="按责任人账号过滤" />
        </el-form-item>
        <el-form-item label="认领状态">
          <el-checkbox v-model="filters.unassigned" :disabled="!!filters.assigneeId.trim()">
            只看未认领
          </el-checkbox>
        </el-form-item>
        <el-form-item label="告警来源">
          <el-select v-model="filters.source" placeholder="全部来源">
            <el-option
              v-for="option in sourceOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="最近观测起">
          <el-input v-model="filters.from" maxlength="40" placeholder="2026-12-01T00:00:00Z" />
        </el-form-item>
        <el-form-item label="最近观测止">
          <el-input v-model="filters.to" maxlength="40" placeholder="2026-12-31T23:59:59Z" />
        </el-form-item>
        <div class="incident-filter-actions">
          <el-button type="primary" :disabled="loading" native-type="submit">筛选事件</el-button>
          <el-button :disabled="loading" @click="resetFilters">重置</el-button>
        </div>
      </el-form>
      <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon>
        <el-button text @click="load()">重试</el-button>
      </el-alert>
      <div class="incident-summary" aria-label="当前页事件统计" role="group">
        <span class="incident-summary__label">当前页</span>
        <span>待认领 <strong>{{ openCount }}</strong></span>
        <span>调查中 <strong>{{ investigatingCount }}</strong></span>
        <span>SEV1 <strong :class="{ 'is-critical': criticalCount > 0 }">{{ criticalCount }}</strong></span>
      </div>
      <div v-if="loading && !incidents.length" class="empty-state" role="status">
        <el-skeleton :rows="4" animated />
        <h3>正在获取事件</h3>
        <p>请稍候，正在连接工作台。</p>
      </div>
      <el-empty
        v-else-if="!incidents.length && !error"
        description="暂无符合条件的事件"
        :image-size="72"
      >
        <p>新告警接入并完成聚合后，会显示在这里。</p>
        <small>你也可以调整筛选条件，再次查询。</small>
      </el-empty>
      <ul v-else-if="incidents.length && useCards" class="incident-cards" aria-label="事件列表">
        <li v-for="{ row, sla } in cardRows" :key="row.incidentId" class="incident-card">
          <div class="incident-card__badges">
            <el-tag :type="severityTone(row.severity)" effect="plain">{{ row.severity }}</el-tag>
            <el-tag :type="statusTone(row.status)">{{ statusText(row.status) }}</el-tag>
            <el-tag type="info" effect="plain">{{ row.environment }}</el-tag>
          </div>
          <h3><button type="button" class="incident-card__title" @click="openIncident(row.incidentId)">{{ row.title }}</button></h3>
          <p class="incident-card__service">{{ row.service }} · {{ row.incidentId.slice(0, 12) }}</p>
          <dl class="incident-card__meta">
            <div><dt>责任人</dt><dd>{{ row.assigneeId || '待分配' }}</dd></div>
            <div><dt>告警数</dt><dd>{{ row.alertCount }}</dd></div>
            <div><dt>最近观测</dt><dd>{{ formatTime(row.lastObservedAt) }}</dd></div>
            <div>
              <dt>ACK SLA</dt>
              <dd>
                <el-tag v-if="sla.phase !== 'none'" :type="ackSlaTagType(sla.tone)" size="small">{{ sla.label }}</el-tag>
                <span v-else>—</span>
              </dd>
            </div>
          </dl>
        </li>
      </ul>
      <div v-else-if="incidents.length" class="table-scroll incident-results">
        <el-table :data="incidents" row-key="incidentId" stripe style="width: 100%">
          <el-table-column label="事件 / 服务" min-width="200">
            <template #default="{ row }">
              <el-button class="incident-title-button" text type="primary" @click="openIncident(row.incidentId)">
                {{ row.title }}
              </el-button>
              <span class="cell-subline"
                >{{ row.service }} <i>·</i> {{ row.incidentId.slice(0, 12) }}</span
              >
            </template>
          </el-table-column>
          <el-table-column label="严重程度" width="88">
            <template #default="{ row }">
              <el-tag :type="severityTone(row.severity)" effect="plain">{{ row.severity }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="当前状态" width="96">
            <template #default="{ row }">
              <el-tag :type="statusTone(row.status)">{{ statusText(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="ACK SLA" width="155">
            <template #default="{ row }">
              <el-tag
                v-if="rowSla(row).phase !== 'none'"
                :type="ackSlaTagType(rowSla(row).tone)"
                effect="light"
                size="small"
              >
                {{ rowSla(row).label }}
              </el-tag>
              <span v-else>—</span>
            </template>
          </el-table-column>
          <el-table-column label="环境" width="85">
            <template #default="{ row }">
              <el-tag type="info" effect="plain">{{ row.environment }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="告警数" width="70" align="right" prop="alertCount" />
          <el-table-column label="责任人" width="105">
            <template #default="{ row }">{{ row.assigneeId || '待分配' }}</template>
          </el-table-column>
          <el-table-column label="最近观测" width="135">
            <template #default="{ row }">{{ formatTime(row.lastObservedAt) }}</template>
          </el-table-column>
          <el-table-column width="56" align="center" class-name="incident-actions-cell">
            <template #header><span class="sr-only">操作</span></template>
            <template #default="{ row }">
              <el-button
                class="incident-open-button"
                text
                size="small"
                :aria-label="'查看事件：' + row.title"
                @click="openIncident(row.incidentId)"
              >
                ↗
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
      <footer class="table-footer">
        <span>共 {{ total }} 个事件 · 每页 20 条</span>
        <el-pagination
          layout="prev, pager, next"
          :total="total"
          :page-size="20"
          :current-page="page"
          :pager-count="5"
          :disabled="loading"
          @current-change="load"
        />
      </footer>
    </section>
    <p class="workspace-note">告警恢复信号会被记录；事件关闭须以恢复验证及人工确认为依据。</p>
    <IncidentDrawer
      v-if="selectedId"
      :key="selectedId"
      :incident-id="selectedId"
      :authorization="authorization"
      :panel="panel"
      :work-order-id="workOrderId"
      @close="openIncident()"
      @open-incident="openIncident"
      @select-panel="selectPanel"
      @updated="load()"
      @expired="expire"
    />
  </main>
</template>
