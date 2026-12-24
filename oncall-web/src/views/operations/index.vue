<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useResizeObserver } from '@vueuse/core'
import CostPanel from '@/components/operations/CostPanel.vue'
import { useTheme } from '@/composables/useTheme'
import { usePermissionStore } from '@/stores/permission'
import { BarChart } from 'echarts/charts'
import {
  GridComponent,
  LegendComponent,
  TooltipComponent,
} from 'echarts/components'
import * as echarts from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import type { ECharts, EChartsOption } from 'echarts'
import type { IncidentFilters } from '@/types'
import { emptyIncidentFilters, routePath } from '@/router'
import { ApiError, createApi, errorMessage } from '@/api/client'

// 按需注册：整包 `import * as echarts from 'echarts'` 会把全部图表与组件打进来，
// 这里只用到堆叠柱状图 + 网格/图例/提示框 + Canvas 渲染器。
echarts.use([BarChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

interface Stats {
  service: string
  environment: string
  incidents: number
  active: number
  closed: number
  activeSev1?: number
  activeSev2?: number
  unacknowledged?: number
  oldestUnacknowledgedAt?: string | null
  acknowledgementSamples: number
  mttaSeconds: number | null
  recoverySamples: number
  mttrSeconds: number | null
}
interface DeliveryStats {
  deliveries: number
  duplicateDeliveries: number
  alertEvents: number
}
interface MetricDefinition {
  key: string
  label: string
  timeField: string
  definition: string
  exclusion: string
  denominator: string
}
const props = defineProps<{ authorization: string; overview?: boolean }>()
const emit = defineEmits<{ unauthorized: []; openIncidents: [filters: IncidentFilters] }>()
const permission = usePermissionStore()
/**
 * 成本面板由独立按钮权限 `cost:read` 控制（V66 挂在内置管理员角色上），
 * 不再按角色硬编码；权限接口失败时权限集合为空，面板不渲染也不请求成本接口。
 */
const canReadCost = computed(() => permission.can('cost:read'))
const options = ref({ service: '', environment: '', days: 7 })
const displayedFilters = ref(emptyIncidentFilters)
const groups = ref<Stats[]>([])
const deliveries = ref<DeliveryStats>({ deliveries: 0, duplicateDeliveries: 0, alertEvents: 0 })
const definitions = ref<MetricDefinition[]>([])
const updatedAt = ref('')
const asOf = ref(0)
const minePath = computed(() =>
  routePath({
    kind: 'work-orders',
    mine: true,
    service: displayedFilters.value.service,
    environment: displayedFilters.value.environment,
  }),
)
const counts = computed(() =>
  groups.value.reduce(
    (total, group) => ({
      incidents: total.incidents + group.incidents,
      active: total.active + group.active,
      closed: total.closed + group.closed,
      sev1: total.sev1 + (group.activeSev1 ?? 0),
      sev2: total.sev2 + (group.activeSev2 ?? 0),
      waiting: total.waiting + (group.unacknowledged ?? 0),
      oldest: Math.min(
        total.oldest,
        group.oldestUnacknowledgedAt ? Date.parse(group.oldestUnacknowledgedAt) : Infinity,
      ),
    }),
    { incidents: 0, active: 0, closed: 0, sev1: 0, sev2: 0, waiting: 0, oldest: Infinity },
  ),
)
const longest = computed(() =>
  Number.isFinite(counts.value.oldest) ? (asOf.value - counts.value.oldest) / 1000 : null,
)
const error = ref('')
const loading = ref(false)
let pending: AbortController | undefined

async function refresh() {
  pending?.abort()
  const controller = new AbortController()
  pending = controller
  loading.value = true
  error.value = ''
  const end = Date.now()
  const query = new URLSearchParams({
    from: new Date(end - options.value.days * 86400000).toISOString(),
    to: new Date(end).toISOString(),
  })
  const filters = {
    ...emptyIncidentFilters,
    service: options.value.service.trim(),
    environment: options.value.environment,
  }
  if (filters.service) query.set('service', filters.service)
  if (filters.environment) query.set('environment', filters.environment)
  try {
    const data = await createApi(props.authorization).request<{
      groups: Stats[]
      deliveries?: DeliveryStats
      definitions?: MetricDefinition[]
    }>('/operations/incidents?' + query, { signal: controller.signal })
    if (!controller.signal.aborted) {
      groups.value = data.groups
      deliveries.value = data.deliveries ?? { deliveries: 0, duplicateDeliveries: 0, alertEvents: 0 }
      definitions.value = data.definitions ?? []
      displayedFilters.value = filters
      asOf.value = end
      updatedAt.value = new Date(end).toLocaleString('zh-CN')
    }
  } catch (cause) {
    if (controller.signal.aborted) return
    groups.value = []
    deliveries.value = { deliveries: 0, duplicateDeliveries: 0, alertEvents: 0 }
    definitions.value = []
    if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
    else error.value = errorMessage(cause)
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}
function duration(seconds: number | null) {
  return seconds === null
    ? '—'
    : new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 1 }).format(seconds) + ' 秒'
}

/** 服务维度的处置中 / 已关闭对比，只取事件数最多的前 8 个服务，避免横向标签挤成一团。 */
const chartRef = ref<HTMLDivElement>()
const { isDark } = useTheme()
let chart: ECharts | undefined

function chartOption(container: HTMLDivElement): EChartsOption {
  const rows = [...groups.value].sort((a, b) => b.active - a.active).slice(0, 8).reverse()
  // Canvas 不能直接解析 CSS var()；读取当前主题的计算值。
  const theme = getComputedStyle(container)
  const color = (token: string) => theme.getPropertyValue(`--ui-${token}`).trim()
  const muted = color('muted')
  const border = color('border')
  return {
    grid: { left: 8, right: 16, top: 8, bottom: 8, containLabel: true },
    tooltip: {
      trigger: 'axis',
      backgroundColor: color('surface'),
      borderColor: border,
      textStyle: { color: color('text') },
      axisPointer: { type: 'shadow', shadowStyle: { color: color('hover') } },
    },
    legend: {
      top: 0,
      right: 0,
      itemWidth: 10,
      itemHeight: 10,
      textStyle: { fontSize: 12, color: muted },
      inactiveColor: muted,
    },
    xAxis: {
      type: 'value',
      splitLine: { lineStyle: { color: color('line') } },
      axisLabel: { fontSize: 11, color: muted },
    },
    yAxis: {
      type: 'category',
      data: rows.map((row) => row.service + ' · ' + row.environment),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: border } },
      axisLabel: { fontSize: 11, color: muted },
    },
    series: [
      {
        name: '处置中',
        type: 'bar',
        stack: 'total',
        data: rows.map((row) => row.active),
        itemStyle: { color: color('brand') },
      },
      {
        name: '已关闭',
        type: 'bar',
        stack: 'total',
        data: rows.map((row) => row.closed),
        itemStyle: { color: color('success') },
      },
    ],
  }
}

watch(
  [chartRef, groups, isDark],
  ([container]) => {
    if (chart && chart.getDom() !== container) {
      chart.dispose()
      chart = undefined
    }
    if (!container || !groups.value.length) return
    chart ??= echarts.init(container)
    chart.setOption(chartOption(container))
  },
  // 图表容器由 v-else 分支渲染，必须等 DOM 更新后再 init，否则拿到的是 null。
  { flush: 'post' },
)
useResizeObserver(chartRef, () => chart?.resize())

onMounted(() => {
  void refresh()
})
onUnmounted(() => {
  pending?.abort()
  chart?.dispose()
})
</script>

<template>
  <main id="operations" class="content">
    <h1>{{ overview ? '事件总览' : '运营看板' }}</h1>
    <el-form class="ops-filters" label-position="top" @submit.prevent="refresh">
      <el-form-item label="服务名">
        <el-input v-model="options.service" maxlength="120" />
      </el-form-item>
      <el-form-item label="环境">
        <el-select v-model="options.environment" aria-label="环境" placeholder="全部">
          <el-option label="全部" value="" />
          <el-option
            v-for="env in ['dev', 'test', 'staging', 'prod']"
            :key="env"
            :label="env"
            :value="env"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="发生时间">
        <el-select v-model="options.days" aria-label="发生时间">
          <el-option v-if="overview" :value="1 / 24" label="最近 1 小时" />
          <el-option :value="1" label="最近 24 小时" />
          <el-option :value="7" label="最近 7 天" />
          <el-option :value="30" label="最近 30 天" />
          <el-option :value="90" label="最近 90 天" />
        </el-select>
      </el-form-item>
      <el-button type="primary" native-type="submit" :disabled="loading">查询</el-button>
    </el-form>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon role="alert" />
    <template v-else-if="loading">
      <p role="status">正在读取统计</p>
      <el-skeleton :rows="3" animated />
    </template>
    <el-empty v-else-if="!groups.length" description="当前范围内没有事件。" :image-size="64" />
    <template v-else>
      <section v-if="overview" class="stats" aria-label="范围内事件概览">
        <article class="stat">
          <span>活跃 SEV1</span><strong>{{ counts.sev1 }}</strong>
        </article>
        <article class="stat">
          <span>活跃 SEV2</span><strong>{{ counts.sev2 }}</strong>
        </article>
        <article class="stat">
          <span>尚未认领</span><strong>{{ counts.waiting }}</strong
          ><small>最久 {{ duration(longest) }}</small>
        </article>
        <article class="stat">
          <span>事件</span><strong>{{ counts.incidents }}</strong>
        </article>
        <article class="stat">
          <span>处置中</span><strong>{{ counts.active }}</strong>
        </article>
        <article class="stat">
          <span>已关闭</span><strong>{{ counts.closed }}</strong>
        </article>
      </section>
      <p v-if="overview">截至 {{ updatedAt }}。此处统计事件，监控源健康另行查看。</p>
      <p v-if="overview"><a class="incident-link" :href="minePath">我的工单</a></p>
      <el-button v-if="overview" @click="emit('openIncidents', displayedFilters)">
        查看同一服务与环境的事件
      </el-button>
      <p>事件按首次发生时间纳入统计。认领与恢复时长各使用已有时间戳的事件作为分母。</p>
      <section class="ops-deliveries" aria-label="告警流量口径">
        <article class="stat">
          <span>告警投递数（含重复）</span><strong>{{ deliveries.deliveries }}</strong>
        </article>
        <article class="stat">
          <span>其中重复投递</span><strong>{{ deliveries.duplicateDeliveries }}</strong>
        </article>
        <article class="stat">
          <span>有效 Alert Event 数</span><strong>{{ deliveries.alertEvents }}</strong>
        </article>
      </section>
      <p class="ops-deliveries__note">
        投递量按收到的投递行数计（含重复投递）；有效告警按去重后的 Alert Event 计；聚合后事件按 Incident 首次发生时间计。三者分列，不混算。
      </p>
      <div class="ops-chart" aria-label="服务处置分布">
        <h2>服务处置分布</h2>
        <div ref="chartRef" class="ops-chart__canvas"></div>
      </div>
      <div class="ops-table">
        <el-table :data="groups" :row-key="(row) => row.service + '/' + row.environment">
          <el-table-column prop="service" label="服务" min-width="140" />
          <el-table-column prop="environment" label="环境" min-width="110" />
          <el-table-column prop="incidents" label="事件" min-width="80" />
          <el-table-column prop="active" label="处置中" min-width="90" />
          <el-table-column prop="closed" label="已关闭" min-width="90" />
          <el-table-column label="平均认领时长（样本）" min-width="170">
            <template #default="{ row }">
              {{ duration(row.mttaSeconds) }}（{{ row.acknowledgementSamples }}）
            </template>
          </el-table-column>
          <el-table-column label="平均恢复时长（样本）" min-width="170">
            <template #default="{ row }">
              {{ duration(row.mttrSeconds) }}（{{ row.recoverySamples }}）
            </template>
          </el-table-column>
        </el-table>
      </div>
      <details v-if="definitions.length" class="ops-definitions">
        <summary>指标口径说明</summary>
        <el-table :data="definitions" row-key="key">
          <el-table-column prop="label" label="指标" min-width="140" />
          <el-table-column prop="timeField" label="时间字段" min-width="200" />
          <el-table-column prop="definition" label="定义" min-width="280" />
          <el-table-column prop="exclusion" label="排除条件" min-width="220" />
          <el-table-column prop="denominator" label="分母 / 口径" min-width="200" />
        </el-table>
      </details>
    </template>
    <CostPanel
      v-if="!overview && canReadCost"
      :authorization="authorization"
      @unauthorized="emit('unauthorized')"
    />
  </main>
</template>
<style scoped>
.ops-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
  margin-block: 14px;
}
.ops-table {
  overflow-x: auto;
}
.ops-chart {
  margin-block: 18px;
}
.ops-chart h2 {
  margin: 0 0 10px;
  font-size: 14px;
  color: var(--ui-ink);
}
.ops-chart__canvas {
  width: 100%;
  height: 260px;
}
.ops-deliveries {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-block: 12px 4px;
}
.ops-deliveries__note {
  margin: 0 0 12px;
  color: var(--ui-muted);
  font-size: 13px;
}
.ops-definitions {
  margin-block: 16px 24px;
}
.ops-definitions summary {
  cursor: pointer;
  color: var(--ui-ink);
  font-weight: 600;
  margin-bottom: 8px;
}
</style>
