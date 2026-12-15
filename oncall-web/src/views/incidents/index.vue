<script setup lang="ts">
import { computed, onMounted, watch } from 'vue'
import { storeToRefs } from 'pinia'
import { useRoute, useRouter } from 'vue-router'
import IncidentDrawer from '@/components/incident/IncidentDrawer.vue'
import { formatTime, statusLabels } from '@/utils/presentation'
import type { IncidentFilters } from '@/types'
import { useSessionStore } from '@/stores/session'
import { useIncidentStore } from '@/stores/incidents'
import { useAuthStore } from '@/stores/auth'
import { parseIncidentPanel } from '@/router'
import { routeLocation } from '@/router'
import type { IncidentPanel } from '@/router'

const route = useRoute()
const router = useRouter()

const session = useSessionStore()
const { authorization } = storeToRefs(session)
const incidentStore = useIncidentStore()
const { applied, criticalCount, error, filters, incidents, investigatingCount, lastUpdated, loading, openCount, page, total } =
  storeToRefs(incidentStore)
const { load, loadFromFilters, setUnauthorizedHandler } = incidentStore
const auth = useAuthStore()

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
  }
}

function submitFilters(): void {
  void load(1, true)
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
      incoming.service !== next.service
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
  void loadFromFilters(locationFilters())
})
</script>

<template>
  <main id="incidents" class="content">
    <section class="page-heading">
      <div>
        <span class="eyebrow">INCIDENTS</span>
        <h1>事件工作台</h1>
        <p>聚合告警，明确责任，让每一次故障处理有迹可循。</p>
      </div>
      <el-button class="refresh" :loading="loading" @click="load()">
        <span v-if="!loading" aria-hidden="true">↻</span>
        {{ loading ? '刷新中…' : '刷新事件' }}
      </el-button>
    </section>
    <section class="stats" aria-label="事件统计">
      <article class="stat">
        <div><span>筛选结果</span><span class="stat-symbol blue">▦</span></div>
        <strong>{{ total }}</strong
        ><small>符合当前条件的全部事件</small>
      </article>
      <article class="stat">
        <div><span>待认领</span><span class="stat-symbol orange">◷</span></div>
        <strong>{{ openCount }}</strong
        ><small>当前页待确认的事件</small>
      </article>
      <article class="stat">
        <div><span>调查中</span><span class="stat-symbol blue">⌕</span></div>
        <strong>{{ investigatingCount }}</strong
        ><small>当前页正在排查的事件</small>
      </article>
      <article class="stat">
        <div><span>严重事件</span><span class="stat-symbol red">!</span></div>
        <strong>{{ criticalCount }}</strong
        ><small>当前页 SEV1 事件</small>
      </article>
    </section>
    <section class="incident-panel" :aria-busy="loading">
      <div class="panel-heading">
        <div>
          <h2>
            事件列表 <span>{{ total }}</span>
          </h2>
          <p>按最近观测时间查看和处理事件</p>
        </div>
        <span v-if="lastUpdated" class="updated"
          ><span></span> 更新于 {{ formatTime(lastUpdated) }}</span
        >
      </div>
      <el-form class="filters" label-position="top" @submit.prevent="submitFilters">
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
        <el-form-item label="所属服务" class="service-filter">
          <el-input v-model="filters.service" maxlength="120" placeholder="输入服务名称" />
        </el-form-item>
        <el-button :disabled="loading" native-type="submit">筛选事件</el-button>
      </el-form>
      <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon>
        <el-button text @click="load()">重试</el-button>
      </el-alert>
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
      <div v-else-if="incidents.length" class="table-scroll">
        <el-table :data="incidents" row-key="incidentId" style="width: 100%">
          <el-table-column label="事件 / 服务" min-width="220">
            <template #default="{ row }">
              <el-button text type="primary" @click="openIncident(row.incidentId)">
                {{ row.title }}
              </el-button>
              <span class="cell-subline"
                >{{ row.service }} <i>·</i> {{ row.incidentId.slice(0, 12) }}</span
              >
            </template>
          </el-table-column>
          <el-table-column label="严重程度" width="120">
            <template #default="{ row }">
              <el-tag :type="severityTone(row.severity)" effect="plain">{{ row.severity }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="当前状态" width="130">
            <template #default="{ row }">
              <el-tag :type="statusTone(row.status)">{{ statusText(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="环境" width="110">
            <template #default="{ row }">
              <el-tag type="info" effect="plain">{{ row.environment }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="告警数" width="90" align="right" prop="alertCount" />
          <el-table-column label="责任人" width="140">
            <template #default="{ row }">{{ row.assigneeId || '待分配' }}</template>
          </el-table-column>
          <el-table-column label="最近观测" width="150">
            <template #default="{ row }">{{ formatTime(row.lastObservedAt) }}</template>
          </el-table-column>
          <el-table-column width="70">
            <template #header><span class="sr-only">操作</span></template>
            <template #default="{ row }">
              <el-button
                text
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
