<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import {
  evaluationExportPath,
  evaluationFailureLabel,
  evaluationPayload,
  evaluationRunErrorLabel,
  evaluationStates,
  evaluationStrategies,
  evaluationTerminal,
  formatMetric,
  formatRate,
  validateEvaluationForm,
} from '@/api/knowledge'
import type {
  EvaluationAccepted,
  EvaluationCase,
  EvaluationRunView,
  EvaluationStrategy,
} from '@/api/knowledge'

const props = defineProps<{ authorization: string }>()
const emit = defineEmits<{ unauthorized: [] }>()
const api = createApi(props.authorization)
const strategy = ref<EvaluationStrategy>('KEYWORD')
const topK = ref<number>(5)
const rrfK = ref<number>(60)
const datasetVersion = ref('oncall-rag-v1')
const starting = ref(false)
const exporting = ref('')
const error = ref('')
const run = ref<EvaluationRunView>()
const controller = new AbortController()
let disposed = false
let timer: ReturnType<typeof setTimeout> | undefined
const polling = computed(() => run.value?.status === 'QUEUED' || run.value?.status === 'RUNNING')
const completed = computed(() => run.value?.status === 'COMPLETED' && !!run.value.metrics)
const metrics = computed(() => run.value?.metrics ?? null)
const statusType = computed(() => {
  const status = run.value?.status
  return status === 'COMPLETED' ? 'success' : status === 'FAILED' ? 'danger' : 'warning'
})
const failedCases = computed(() => run.value?.cases.filter((item) => !item.passed) ?? [])

function stopPolling(): void {
  if (timer) {
    clearTimeout(timer)
    timer = undefined
  }
}
function fail(cause: unknown): void {
  if (disposed || controller.signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) {
    emit('unauthorized')
    return
  }
  error.value = errorMessage(cause)
}
function candidateSummary(value: unknown): string {
  const row = value as EvaluationCase
  if (!row.candidates.length) return '（无候选）'
  return row.candidates
    .slice(0, 3)
    .map((item) => {
      const ranks = [
        item.keywordRank ? 'k=' + item.keywordRank : '',
        item.denseRank ? 'd=' + item.denseRank : '',
      ]
        .filter(Boolean)
        .join('/')
      return '#' + item.rank + ' ' + item.docId + (ranks ? '（' + ranks + '）' : '')
    })
    .join('；')
}
async function refresh(): Promise<void> {
  const runId = run.value?.runId
  if (!runId) return
  try {
    const view = await api.request<EvaluationRunView>(
      '/knowledge/evaluations/' + encodeURIComponent(runId) + '?format=json',
      { signal: controller.signal },
    )
    if (disposed) return
    run.value = view
    error.value = ''
    if (!evaluationTerminal(view.status)) {
      timer = setTimeout(() => {
        void refresh()
      }, 1200)
    }
  } catch (cause) {
    fail(cause)
  }
}
async function start(): Promise<void> {
  const form = {
    strategy: strategy.value,
    topK: topK.value,
    rrfK: rrfK.value,
    datasetVersion: datasetVersion.value,
  }
  const invalid = validateEvaluationForm(form)
  if (invalid) {
    error.value = invalid
    return
  }
  error.value = ''
  stopPolling()
  starting.value = true
  try {
    const accepted = await api.request<EvaluationAccepted>('/knowledge/evaluations', {
      method: 'POST',
      body: JSON.stringify(evaluationPayload(form)),
      signal: controller.signal,
    })
    if (disposed) return
    run.value = {
      runId: accepted.runId,
      datasetVersion: datasetVersion.value.trim(),
      strategy: strategy.value,
      topK: topK.value,
      rrfK: rrfK.value,
      status: accepted.status,
      requestedBy: '',
      cases: [],
    }
    timer = setTimeout(() => {
      void refresh()
    }, 600)
  } catch (cause) {
    fail(cause)
  } finally {
    starting.value = false
  }
}
async function download(format: 'json' | 'markdown' | 'csv'): Promise<void> {
  const runId = run.value?.runId
  if (!runId || exporting.value) return
  error.value = ''
  exporting.value = format
  try {
    let content: string
    let filename: string
    let type: string
    if (format === 'json') {
      const view = await api.request<EvaluationRunView>(
        '/knowledge/evaluations/' + encodeURIComponent(runId) + '?format=json',
        { signal: controller.signal },
      )
      content = JSON.stringify(view, null, 2)
      filename = 'rag-eval-' + runId + '.json'
      type = 'application/json'
    } else {
      const response = await fetch('/api/v1' + evaluationExportPath(runId, format), {
        headers: { Authorization: props.authorization, Accept: '*/*' },
        credentials: 'omit',
        cache: 'no-store',
        signal: controller.signal,
      })
      if (!response.ok) throw await responseError(response)
      content = await response.text()
      filename = 'rag-eval-' + runId + (format === 'markdown' ? '.md' : '.csv')
      type = format === 'markdown' ? 'text/markdown' : 'text/csv'
    }
    if (disposed) return
    const url = URL.createObjectURL(new Blob([content], { type: type + ';charset=utf-8' }))
    const link = document.createElement('a')
    link.href = url
    link.download = filename
    link.click()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (cause) {
    fail(cause)
  } finally {
    exporting.value = ''
  }
}
async function responseError(response: Response): Promise<ApiError> {
  let code = 'HTTP_ERROR'
  let message = '导出失败，请稍后重试'
  let requestId: string | undefined
  try {
    const body = (await response.json()) as Record<string, unknown>
    if (typeof body.code === 'string') code = body.code
    if (typeof body.message === 'string') message = body.message
    if (typeof body.requestId === 'string') requestId = body.requestId
  } catch {
    // 非 JSON 错误响应沿用默认文案
  }
  return new ApiError(response.status, code, message, requestId)
}
onUnmounted(() => {
  disposed = true
  stopPolling()
  controller.abort()
})
</script>

<template>
  <section class="incident-panel kb-evaluation">
    <div class="panel-heading">
      <div>
        <h2>离线检索评测</h2>
        <p>在固定语料（25 篇文档 / 57 题）上执行可复现的检索策略回归评测</p>
      </div>
      <el-tag v-if="run" :type="statusType" effect="plain">
        {{ evaluationStates[run.status] ?? run.status }}
      </el-tag>
    </div>
    <el-alert class="kb-eval-note" type="info" :closable="false" show-icon>
      <template #title>
        仅衡量检索命中质量（{{
          metrics?.metricScope ?? 'RETRIEVAL_ONLY'
        }}），不代表根因诊断正确率；生成质量固定为
        {{ metrics?.generationQuality ?? 'NOT_EVALUATED' }}。
      </template>
    </el-alert>
    <el-form class="kb-eval-form" label-position="top" @submit.prevent="start">
      <el-form-item label="评测策略">
        <el-select v-model="strategy" aria-label="评测策略" :disabled="starting">
          <el-option
            v-for="option in evaluationStrategies"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="TopK">
        <el-input-number
          v-model="topK"
          :min="1"
          :max="20"
          :step="1"
          :disabled="starting"
          aria-label="TopK"
        />
      </el-form-item>
      <el-form-item label="RRF k">
        <el-input-number
          v-model="rrfK"
          :min="1"
          :max="1000"
          :step="1"
          :disabled="starting"
          aria-label="RRF k"
        />
      </el-form-item>
      <el-form-item label="数据集版本">
        <el-input
          v-model="datasetVersion"
          maxlength="64"
          :disabled="starting"
          placeholder="oncall-rag-v1"
        />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" native-type="submit" :disabled="starting || polling">
          {{ starting ? '提交中…' : polling ? '评测进行中…' : '开始评测' }}
        </el-button>
      </el-form-item>
    </el-form>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
    <template v-if="run">
      <el-alert
        v-if="run.status === 'FAILED'"
        class="kb-eval-feedback"
        type="error"
        :title="evaluationRunErrorLabel(run.errorCode)"
        :closable="false"
        show-icon
      />
      <el-descriptions class="kb-eval-summary" :column="3" border size="small">
        <el-descriptions-item label="运行 ID">{{ run.runId }}</el-descriptions-item>
        <el-descriptions-item label="数据集版本">{{ run.datasetVersion }}</el-descriptions-item>
        <el-descriptions-item label="策略配置">
          {{ run.strategy }} · TopK={{ run.topK }} · RRF k={{ run.rrfK }}
        </el-descriptions-item>
        <el-descriptions-item label="请求人">{{ run.requestedBy || '—' }}</el-descriptions-item>
        <el-descriptions-item label="耗时">
          {{ run.durationMs != null ? run.durationMs + ' ms' : '—' }}
        </el-descriptions-item>
        <el-descriptions-item label="开始 / 完成">
          {{ run.startedAt || '—' }} → {{ run.completedAt || '—' }}
        </el-descriptions-item>
      </el-descriptions>
      <template v-if="metrics">
        <div class="kb-eval-metrics">
          <el-card shadow="never" class="kb-eval-metric">
            <span>Recall@5</span>
            <strong>{{ formatMetric(metrics.recallAt5) }}</strong>
          </el-card>
          <el-card shadow="never" class="kb-eval-metric">
            <span>Recall@10</span>
            <strong>{{ formatMetric(metrics.recallAt10) }}</strong>
          </el-card>
          <el-card shadow="never" class="kb-eval-metric">
            <span>MRR@10</span>
            <strong>{{ formatMetric(metrics.mrrAt10) }}</strong>
          </el-card>
          <el-card shadow="never" class="kb-eval-metric">
            <span>nDCG@10</span>
            <strong>{{ formatMetric(metrics.ndcgAt10) }}</strong>
          </el-card>
          <el-card shadow="never" class="kb-eval-metric">
            <span>TopK 命中率（Recall@K）</span>
            <strong>{{ formatMetric(metrics.recallAtK) }}</strong>
          </el-card>
          <el-card shadow="never" class="kb-eval-metric">
            <span>通过题数</span>
            <strong>{{ metrics.passedCases }} / {{ metrics.totalCases }}</strong>
          </el-card>
          <el-card shadow="never" class="kb-eval-metric">
            <span>P95 时延</span>
            <strong>{{ metrics.p95LatencyMs }} ms</strong>
          </el-card>
          <el-card shadow="never" class="kb-eval-metric">
            <span>无答案题非空率</span>
            <strong>{{ formatRate(metrics.unanswerableNonEmptyRate) }}</strong>
          </el-card>
        </div>
        <div class="kb-eval-export">
          <el-button :disabled="!completed || !!exporting" @click="download('json')">
            导出 JSON
          </el-button>
          <el-button :disabled="!completed || !!exporting" @click="download('markdown')">
            导出 Markdown
          </el-button>
          <el-button :disabled="!completed || !!exporting" @click="download('csv')">
            导出 CSV
          </el-button>
        </div>
        <h3>门禁检查</h3>
        <el-table :data="metrics.targets" size="small">
          <el-table-column prop="metric" label="指标" min-width="180" />
          <el-table-column prop="comparator" label="比较" width="80" />
          <el-table-column label="目标" width="100">
            <template #default="{ row }">{{ formatMetric(row.target) }}</template>
          </el-table-column>
          <el-table-column label="实际" width="100">
            <template #default="{ row }">{{ formatMetric(row.actual) }}</template>
          </el-table-column>
          <el-table-column label="结果" width="90">
            <template #default="{ row }">
              <el-tag :type="row.passed ? 'success' : 'danger'" effect="plain" size="small">
                {{ row.passed ? '通过' : '未通过' }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
        <h3>失败案例（{{ failedCases.length }}）</h3>
        <el-empty v-if="!failedCases.length" description="本次运行没有失败案例" :image-size="56" />
        <el-table v-else :data="failedCases" size="small">
          <el-table-column prop="caseId" label="题号" width="90" />
          <el-table-column prop="query" label="问题" min-width="200" />
          <el-table-column label="归因" width="170">
            <template #default="{ row }">
              {{ evaluationFailureLabel(row.failureCode) }}
            </template>
          </el-table-column>
          <el-table-column label="预期文档" min-width="150">
            <template #default="{ row }">
              {{ row.expectedDocIds.join('、') || '—' }}
            </template>
          </el-table-column>
          <el-table-column label="实际 TopK 文档" min-width="190">
            <template #default="{ row }">
              {{ row.actualDocIds.join('、') || '（空）' }}
            </template>
          </el-table-column>
          <el-table-column label="首个相关排名" width="110">
            <template #default="{ row }">{{ row.firstRelevantRank ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="候选 Top3" min-width="240">
            <template #default="{ row }">{{ candidateSummary(row) }}</template>
          </el-table-column>
        </el-table>
      </template>
    </template>
  </section>
</template>

<style scoped>
.kb-evaluation {
  margin-top: 18px;
}
.kb-eval-note {
  margin-bottom: 14px;
}
.kb-eval-form {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 0 16px;
  align-items: end;
}
.kb-eval-feedback {
  margin-top: 12px;
}
.kb-eval-summary {
  margin-top: 14px;
}
.kb-eval-metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(170px, 1fr));
  gap: 12px;
  margin-top: 14px;
}
.kb-eval-metric :deep(.el-card__body) {
  display: grid;
  gap: 6px;
}
.kb-eval-metric span {
  font-size: 12px;
  color: var(--ui-muted);
}
.kb-eval-metric strong {
  font-size: 20px;
  color: var(--ui-ink);
}
.kb-eval-export {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 14px 0;
}
.kb-evaluation h3 {
  margin: 16px 0 8px;
  font-size: 14px;
  color: var(--ui-ink);
}
</style>
