<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, errorMessage } from '@/api/client'
import {
  BUDGET_STATE_LABELS,
  COST_SESSION_ID_PATTERN,
  fetchBudgetStatus,
  fetchCostTotals,
  type BudgetState,
  type BudgetStatus,
  type CostTotal,
} from '@/api/analytics'

const props = defineProps<{ authorization: string }>()
const emit = defineEmits<{ unauthorized: [] }>()

const groupBy = ref<'model' | 'session'>('model')
const days = ref(7)
const sessionId = ref('')
const rows = ref<CostTotal[]>([])
const loading = ref(false)
const error = ref('')
const budget = ref<BudgetStatus | null>(null)
const budgetLoading = ref(false)
const budgetError = ref('')
let pending: AbortController | undefined

const BUDGET_TAG_TYPES: Readonly<Record<BudgetState, 'info' | 'success' | 'warning' | 'danger'>> = {
  DISABLED: 'info',
  NORMAL: 'success',
  WARNING: 'warning',
  EXCEEDED: 'danger',
}

const summary = computed(() =>
  rows.value.reduce(
    (total, row) => ({
      calls: total.calls + row.calls,
      actual: total.actual + row.actualReports,
      estimate: total.estimate + row.estimateReports,
    }),
    { calls: 0, actual: 0, estimate: 0 },
  ),
  )

async function refreshCost(controller: AbortController) {
  loading.value = true
  error.value = ''
  const trimmed = sessionId.value.trim()
  if (trimmed && !COST_SESSION_ID_PATTERN.test(trimmed)) {
    loading.value = false
    rows.value = []
    error.value = '会话 ID 需为 UUID（例如 123e4567-e89b-12d3-a456-426614174000）'
    return
  }
  try {
    const result = await fetchCostTotals(
      props.authorization,
      {
        groupBy: groupBy.value,
        days: days.value,
        limit: 100,
        ...(trimmed ? { sessionId: trimmed } : {}),
      },
      controller.signal,
    )
    if (!controller.signal.aborted) rows.value = result
  } catch (cause) {
    if (controller.signal.aborted) return
    rows.value = []
    if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
    else error.value = errorMessage(cause)
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}

async function refreshBudget(controller: AbortController) {
  budgetLoading.value = true
  budgetError.value = ''
  try {
    const result = await fetchBudgetStatus(props.authorization, controller.signal)
    if (!controller.signal.aborted) budget.value = result
  } catch (cause) {
    if (controller.signal.aborted) return
    budget.value = null
    if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
    else budgetError.value = errorMessage(cause)
  } finally {
    if (!controller.signal.aborted) budgetLoading.value = false
  }
}

async function refresh() {
  pending?.abort()
  const controller = new AbortController()
  pending = controller
  // 成本明细与预算快照互不阻塞：预算接口失败不会清空已读取的成本行。
  await Promise.all([refreshCost(controller), refreshBudget(controller)])
}

watch([groupBy, days], () => {
  void refresh()
})

onMounted(() => {
  void refresh()
})
onUnmounted(() => {
  pending?.abort()
})

function rowKey(row: CostTotal): string {
  return [row.sessionId ?? '', row.model, row.provider, row.estimateCurrency ?? '', row.actualCurrency ?? ''].join('/')
}

function formatNumber(value: number): string {
  return new Intl.NumberFormat('zh-CN').format(value)
}

function tokenText(value: number | null, reports: number): string {
  return value === null || reports === 0 ? '—' : formatNumber(value)
}

function moneyText(
  value: number | null,
  currency: string | null,
  reports: number,
  missing: string,
): string {
  if (!reports || value === null) return missing
  const amount = new Intl.NumberFormat('zh-CN', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 6,
  }).format(value)
  return currency ? `${amount} ${currency}（${reports} 次）` : `${amount}（${reports} 次）`
}

function budgetAmount(value: number | null, currency: string | null): string {
  if (value === null) return '—'
  const amount = new Intl.NumberFormat('zh-CN', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 6,
  }).format(value)
  return currency ? `${amount} ${currency}` : amount
}

function budgetPercent(value: number | null): string {
  if (value === null) return '—'
  return `${new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 }).format(value)}%`
}
</script>

<template>
  <section class="cost-panel" aria-label="模型成本面板">
    <header class="cost-panel__head">
      <h2>模型成本</h2>
      <p class="muted">
        实际金额来自供应商回执，估算金额按配置单价计算；两者币种可能不同，页面不做跨币种汇总，缺失的一侧不会用另一侧代替。
      </p>
    </header>
    <section class="budget" aria-label="诊断成本预算概览">
      <header class="budget__head">
        <h3>诊断成本预算（滚动 24 小时）</h3>
        <el-tag
          v-if="budget"
          size="small"
          effect="plain"
          :type="BUDGET_TAG_TYPES[budget.state]"
          data-testid="budget-state"
        >
          {{ BUDGET_STATE_LABELS[budget.state] }}
        </el-tag>
      </header>
      <p v-if="budgetError" class="muted" role="status">预算状态暂不可用：{{ budgetError }}</p>
      <p v-else-if="budgetLoading && !budget" class="muted" role="status">正在加载预算状态…</p>
      <template v-else-if="budget">
        <p v-if="budget.state === 'DISABLED'" class="muted">
          诊断成本预算未启用（默认关闭）。启用后在此展示滚动 24 小时同币种模型估算用量；超限时仅暂停新建诊断会话，事件处置与已有会话不受影响。
        </p>
        <template v-else>
          <el-alert
            v-if="budget.state === 'WARNING'"
            type="warning"
            :closable="false"
            show-icon
            title="诊断成本已达预警线：新建诊断会话仍可创建，每次新建会写入一条预警通知。"
          />
          <el-alert
            v-else-if="budget.state === 'EXCEEDED'"
            type="error"
            :closable="false"
            show-icon
            title="诊断成本已超限：已暂停新建诊断会话（AGENT_BUDGET_EXCEEDED）；事件处置与已有会话不受影响，可转人工排查或等待管理员调整预算。"
          />
          <dl class="budget__facts">
            <div>
              <dt>近 24 小时已用（估算）</dt>
              <dd>{{ budgetAmount(budget.usedLast24Hours, budget.currency) }}</dd>
            </div>
            <div>
              <dt>预算上限</dt>
              <dd>{{ budgetAmount(budget.dailyCostLimit, budget.currency) }}</dd>
            </div>
            <div>
              <dt>已用比例</dt>
              <dd>{{ budgetPercent(budget.usedPercent) }}</dd>
            </div>
            <div>
              <dt>预警线</dt>
              <dd>
                {{ budget.warnPercent }}%（{{ budgetAmount(budget.warnThreshold, budget.currency) }}）
              </dd>
            </div>
            <div>
              <dt>剩余额度</dt>
              <dd>{{ budgetAmount(budget.remaining, budget.currency) }}</dd>
            </div>
            <div>
              <dt>计入估算的记录</dt>
              <dd>{{ formatNumber(budget.pricedReports) }} 条</dd>
            </div>
            <div>
              <dt>未计入估算的记录</dt>
              <dd>{{ formatNumber(budget.unpricedReports) }} 条（无单价或其他币种）</dd>
            </div>
          </dl>
        </template>
      </template>
    </section>
    <el-form class="ops-filters" label-position="top" @submit.prevent="refresh">
      <el-form-item label="分组">
        <el-select v-model="groupBy" aria-label="成本分组">
          <el-option label="按模型" value="model" />
          <el-option label="按会话" value="session" />
        </el-select>
      </el-form-item>
      <el-form-item label="统计天数">
        <el-select v-model="days" aria-label="成本统计天数">
          <el-option :value="1" label="最近 24 小时" />
          <el-option :value="7" label="最近 7 天" />
          <el-option :value="30" label="最近 30 天" />
        </el-select>
      </el-form-item>
      <el-form-item label="会话 ID（可选）">
        <el-input v-model="sessionId" maxlength="36" placeholder="UUID" />
      </el-form-item>
      <el-button type="primary" native-type="submit" :disabled="loading">刷新成本</el-button>
    </el-form>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon role="alert" />
    <div v-else-if="loading" class="state-block"><el-skeleton :rows="2" animated /></div>
    <el-empty v-else-if="!rows.length" description="该范围内没有模型调用记录。" :image-size="56" />
    <template v-else>
      <section class="stats" aria-label="成本覆盖概览">
        <article class="stat">
          <span>调用次数</span><strong>{{ formatNumber(summary.calls) }}</strong>
        </article>
        <article class="stat">
          <span>有实际回执</span><strong>{{ formatNumber(summary.actual) }}</strong><small>次调用</small>
        </article>
        <article class="stat">
          <span>有成本估算</span><strong>{{ formatNumber(summary.estimate) }}</strong><small>次调用</small>
        </article>
      </section>
      <div class="ops-table">
        <el-table :data="rows" :row-key="rowKey">
          <el-table-column
            v-if="groupBy === 'session'"
            prop="sessionId"
            label="会话"
            min-width="180"
            show-overflow-tooltip
          />
          <el-table-column prop="model" label="模型" min-width="120" />
          <el-table-column prop="provider" label="供应商" min-width="90" />
          <el-table-column prop="calls" label="调用" min-width="70" />
          <el-table-column label="输入 Token" min-width="110">
            <template #default="{ row }">
              {{ tokenText(row.inputTokens, row.inputTokenReports) }}
            </template>
          </el-table-column>
          <el-table-column label="输出 Token" min-width="110">
            <template #default="{ row }">
              {{ tokenText(row.outputTokens, row.outputTokenReports) }}
            </template>
          </el-table-column>
          <el-table-column min-width="170">
            <template #header>
              <span>估算成本</span>
              <el-tag size="small" type="info" effect="plain">估算</el-tag>
            </template>
            <template #default="{ row }">
              {{ moneyText(row.costEstimate, row.estimateCurrency, row.estimateReports, '无估算') }}
            </template>
          </el-table-column>
          <el-table-column min-width="170">
            <template #header>
              <span>实际成本</span>
              <el-tag size="small" type="success" effect="plain">实际</el-tag>
            </template>
            <template #default="{ row }">
              {{ moneyText(row.costActual, row.actualCurrency, row.actualReports, '无实际回执') }}
            </template>
          </el-table-column>
        </el-table>
      </div>
    </template>
  </section>
</template>

<style scoped>
.cost-panel {
  margin-block: 22px;
  padding-top: 18px;
  border-top: 1px solid var(--ui-line);
}
.cost-panel__head h2 {
  margin: 0 0 6px;
  font-size: 16px;
  color: var(--ui-ink);
}
.cost-panel__head p {
  margin: 0;
}
.budget {
  margin-block: 14px;
  padding: 12px 14px;
  border: 1px solid var(--ui-line);
  border-radius: 8px;
  background: var(--ui-fill);
}
.budget__head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}
.budget__head h3 {
  margin: 0;
  font-size: 14px;
  color: var(--ui-ink);
}
.budget p {
  margin: 0 0 8px;
}
.budget__facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 8px 16px;
  margin: 10px 0 0;
}
.budget__facts dt {
  font-size: 12px;
  color: var(--ui-muted);
}
.budget__facts dd {
  margin: 2px 0 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--ui-ink);
}
.state-block {
  padding: 8px 0;
}
</style>
