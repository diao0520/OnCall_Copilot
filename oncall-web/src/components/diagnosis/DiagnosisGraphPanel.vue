<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ApiError } from '@/api/client'
import { createGraphLoader, graphNodeLabel, graphStatusLabel, graphDecisionLabel } from '@/api/diagnosis-graph'
import type { GraphState } from '@/api/diagnosis-graph'
import { formatTime } from '@/utils/presentation'

const props = defineProps<{
  sessionId?: string
  authorization: string
  refreshToken?: string
}>()
const emit = defineEmits<{ denied: [cause: ApiError] }>()
const lifetime = new AbortController()
const state = ref<GraphState>({ loading: false, graph: null, error: '' })
const adaptive = computed(() => state.value.graph?.graphVersion === 'readonly-adaptive-v1')
function createLoader() {
  return createGraphLoader(
    props.authorization,
    (value) => {
      state.value = value
    },
    (cause) => {
      emit('denied', cause)
    },
  )
}
let loader = createLoader()
function refresh(): void {
  void loader.load(props.sessionId, lifetime.signal)
}
watch(
  () => props.authorization,
  () => {
    loader.dispose()
    loader = createLoader()
    refresh()
  },
)
watch(() => [props.sessionId, props.refreshToken], refresh, { immediate: true })
onUnmounted(() => {
  lifetime.abort()
  loader.dispose()
})
</script>

<template>
  <section class="diagnosis-graph" aria-label="诊断编排记录">
    <header>
      <h4>诊断编排记录</h4>
      <el-button v-if="sessionId" text type="primary" :disabled="state.loading" @click="refresh">
        刷新编排记录
      </el-button>
    </header>
    <p class="graph-muted">
      {{
        adaptive
          ? '模型在白名单内规划查询，逐工具核对证据并受预算约束；证据不足时保留限制。'
          : '检查点与执行预算用于追踪诊断过程；当前按固定工具批次执行。'
      }}
    </p>
    <el-alert
      v-if="state.error"
      class="graph-alert"
      type="error"
      :title="state.error"
      :closable="false"
      show-icon
    />
    <div v-else-if="state.loading" class="state-block">
      <el-skeleton :rows="3" animated />
    </div>
    <el-empty
      v-else-if="!state.graph"
      :description="
        sessionId
          ? '此会话尚未生成编排记录，或属于启用检查点之前的历史诊断。'
          : '选择诊断后可查看检查点与执行记录。'
      "
      :image-size="72"
    />
    <template v-else>
      <el-descriptions class="graph-summary" :column="2" size="small" border>
        <el-descriptions-item label="编排版本">{{ state.graph.graphVersion }}</el-descriptions-item>
        <el-descriptions-item label="当前节点">
          {{ graphNodeLabel(state.graph.node) }}
        </el-descriptions-item>
        <el-descriptions-item label="执行状态">
          {{ graphStatusLabel(state.graph.status) }}
        </el-descriptions-item>
        <el-descriptions-item label="检查点版本">{{ state.graph.version }}</el-descriptions-item>
        <el-descriptions-item label="工具预占额度">
          {{ state.graph.toolReservations }} / {{ state.graph.maxTools }}
        </el-descriptions-item>
        <el-descriptions-item label="模型预占请求">
          {{ state.graph.modelReservations }} / {{ state.graph.maxModels }}
        </el-descriptions-item>
        <el-descriptions-item label="已计数步骤">
          {{ state.graph.stepCount }} / {{ state.graph.maxSteps }}
        </el-descriptions-item>
        <el-descriptions-item label="执行截止时间">
          {{ formatTime(state.graph.deadlineAt) }}
        </el-descriptions-item>
      </el-descriptions>
      <p class="graph-muted">
        {{
          adaptive
            ? '工具额度在每次查询前预占，不等于成功次数；恢复不会退还已用预算。执行代次'
            : '工具额度按批次预占，不代表实际外呼次数；重启后保留已经使用的预算。执行代次'
        }}
        {{ state.graph.fencingToken }} 用于隔离失去租约的旧任务。
      </p>
      <el-space v-if="state.graph.stopReason" wrap size="small" class="graph-stop">
        <span class="graph-muted">停止原因：</span>
        <el-tag type="warning" size="small" effect="plain">
          {{ graphDecisionLabel(state.graph.stopReason) }}
        </el-tag>
      </el-space>
      <el-space v-if="state.graph.decisions?.length" direction="vertical" fill size="small">
        <el-tag
          v-for="(item, index) in state.graph.decisions"
          :key="index"
          type="info"
          effect="plain"
        >
          {{ graphNodeLabel('RUN_TOOL_' + item.tool.toUpperCase()) }}：{{
            graphDecisionLabel(item.decision)
          }}
        </el-tag>
      </el-space>
      <el-timeline v-if="state.graph.steps.length" class="graph-steps">
        <el-timeline-item
          v-for="step in state.graph.steps"
          :key="step.stepId"
          :timestamp="formatTime(step.startedAt)"
          placement="top"
        >
          <el-card shadow="never">
            <div class="graph-step-title">
              <strong>{{ graphNodeLabel(step.node) }}</strong>
              <el-tag size="small" effect="plain">{{ graphStatusLabel(step.status) }}</el-tag>
            </div>
            <p class="graph-muted">
              第 {{ step.attempt }} 次尝试 · 执行代次 {{ step.fencingToken }}
            </p>
            <p class="graph-muted">
              {{ formatTime(step.startedAt)
              }}<span v-if="step.completedAt"> 至 {{ formatTime(step.completedAt) }}</span>
            </p>
            <el-alert
              v-if="step.status === 'INTERRUPTED'"
              class="graph-alert"
              type="warning"
              title="本次执行已中断；保留原尝试记录，不将未知结果视为成功。"
              :closable="false"
              show-icon
            />
            <el-alert
              v-if="step.errorCode"
              class="graph-alert"
              type="error"
              :title="'错误码：' + step.errorCode"
              :closable="false"
              show-icon
            />
          </el-card>
        </el-timeline-item>
      </el-timeline>
    </template>
  </section>
</template>

<style scoped>
.diagnosis-graph {
  margin-top: 20px;
  padding-top: 18px;
  border-top: 1px solid var(--ui-line);
  overflow-wrap: anywhere;
}
header,
.graph-step-title {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
h4 {
  margin: 0;
  font-size: 14px;
}
.graph-muted {
  color: var(--ui-muted);
  font-size: 12px;
  line-height: 1.8;
  margin: 7px 0;
}
.graph-alert {
  margin-block: 10px;
}
.state-block {
  padding: 8px 0;
}
.graph-summary {
  margin-block: 14px;
}
/* descriptions 的溢出修正见 assets/styles/element-ui.css 第 4 节。 */
.graph-stop {
  margin-block: 6px;
}
.graph-steps {
  margin-top: 14px;
  padding-left: 0;
}
.graph-step-title {
  font-size: 12px;
}
</style>
