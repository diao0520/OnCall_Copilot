<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import RecoveryPanel from '@/components/ticket/RecoveryPanel.vue'
import RecoveryOverridePanel from '@/components/ticket/RecoveryOverridePanel.vue'
import DispositionHistory from '@/components/ticket/DispositionHistory.vue'
import { ApiError, createApi } from '@/api/client'
import { formatTime } from '@/utils/presentation'
import {
  createTicketCommand,
  createTicketLoader,
  ticketActionLabel,
  ticketErrorMessage,
  ticketStatusLabel,
} from '@/api/tickets'
import type {
  Approval,
  TicketCommand,
  TicketPayload,
  TicketState,
  WorkOrder,
  WorkOrderHistory,
} from '@/api/tickets'
import type { Incident } from '@/types'

const props = defineProps<{ incident: Incident; authorization: string; workOrderId?: string }>()
const emit = defineEmits<{ expired: []; updated: [] }>()
let lifetime = new AbortController()
const now = ref(Date.now())
const clock = setInterval(() => {
  now.value = Date.now()
}, 1000)
const state = ref<TicketState>({
  loading: false,
  capabilities: null,
  username: '',
  approvals: [],
  orders: [],
  error: '',
})
const selectedApproval = ref<Approval>(),
  selectedOrder = ref<WorkOrder>(),
  history = ref<WorkOrderHistory[]>([])
const executions = ref<
  {
    executionId: string
    status: string
    errorCode: string | null
    workOrderId: string | null
    requestedBy: string
    approvedVersion: number
    occurredAt: string
  }[]
>([])
const saving = ref(false),
  error = ref(''),
  notice = ref(''),
  version = ref(props.incident.version)
const title = ref(props.incident.title),
  proposal = ref(''),
  assignee = ref(''),
  risk = ref('LOW'),
  sessionId = ref('')
const decisionReason = ref(''),
  decisionTitle = ref(''),
  decisionProposal = ref(''),
  decisionAssignee = ref('')
const action = ref(''),
  actionReason = ref(''),
  actionAssignee = ref(''),
  actualActions = ref(''),
  actionResult = ref(''),
  evidence = ref(''),
  performedAt = ref('')
let selection = 0
const commands = new Map<string, TicketCommand<unknown>>()
function clearSensitive() {
  selection++
  saving.value = false
  state.value = {
    loading: false,
    capabilities: null,
    username: '',
    approvals: [],
    orders: [],
    error: '',
  }
  selectedApproval.value = undefined
  selectedOrder.value = undefined
  history.value = []
  executions.value = []
  commands.clear()
  decisionReason.value = ''
  decisionTitle.value = ''
  decisionProposal.value = ''
  decisionAssignee.value = ''
  title.value = ''
  proposal.value = ''
  assignee.value = ''
  action.value = ''
  actionReason.value = ''
  actionAssignee.value = ''
  performedAt.value = ''
  sessionId.value = ''
  actualActions.value = ''
  actionResult.value = ''
  evidence.value = ''
  notice.value = ''
}
function denied(cause: ApiError) {
  lifetime.abort()
  clearSensitive()
  error.value = ticketErrorMessage(cause)
  if (cause.status === 401) emit('expired')
}
let loader = createTicketLoader(
  props.authorization,
  (value) => {
    state.value = value
  },
  denied,
)
const canApprove = computed(
  () =>
    !!state.value.capabilities?.canApprove &&
    selectedApproval.value?.requestedBy !== state.value.username &&
    selectedApproval.value?.status === 'PENDING' &&
    Date.parse(selectedApproval.value.expiresAt) > now.value,
)
const canCancel = computed(
  () =>
    selectedApproval.value?.status === 'PENDING' &&
    selectedApproval.value.requestedBy === state.value.username,
)
const canExecute = computed(
  () =>
    !!state.value.capabilities?.canExecute &&
    selectedApproval.value?.status === 'APPROVED' &&
    selectedApproval.value.errorCode !== 'EVIDENCE_REVOKED' &&
    selectedApproval.value.approvedVersion !== null &&
    Date.parse(selectedApproval.value.expiresAt) > now.value,
)
const allowedActions = computed(() =>
  (selectedOrder.value?.allowedActions ?? []).filter((item) =>
    ['ASSIGN', 'START', 'SUBMIT_FOR_VERIFICATION', 'RETURN_TO_PROGRESS'].includes(item),
  ),
)
async function refresh() {
  const signal = lifetime.signal
  const id = props.incident.incidentId
  const authorization = props.authorization
  await loader.load(id, signal)
  if (signal.aborted) return
  try {
    const incident = await createApi(authorization).request<Incident>(
      '/incidents/' + encodeURIComponent(id),
      { signal },
    )
    if (!signal.aborted) version.value = incident.version
  } catch (cause) {
    if (!signal.aborted) handle(cause)
  }
}
function handle(cause: unknown) {
  if (lifetime.signal.aborted) return
  if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) denied(cause)
  else error.value = ticketErrorMessage(cause)
}
async function mutate<T>(path: string, payload: unknown): Promise<T | undefined> {
  if (saving.value) return
  const signal = lifetime.signal
  saving.value = true
  error.value = ''
  notice.value = ''
  const identity = path + '\n' + JSON.stringify(payload)
  let command = commands.get(identity)
  if (!command) {
    command = createTicketCommand(props.authorization, path, payload)
    commands.set(identity, command)
  }
  try {
    const result = await command.send(signal)
    if (signal.aborted) return
    commands.delete(identity)
    emit('updated')
    return result as T
  } catch (cause) {
    if (signal.aborted) return
    if (cause instanceof ApiError && cause.status === 409) {
      await refresh()
      if (signal.aborted) return
      error.value = ticketErrorMessage(cause)
    } else handle(cause)
  } finally {
    if (!signal.aborted) saving.value = false
  }
}
async function requestApproval() {
  const signal = lifetime.signal
  const result = await mutate<Approval>('/approvals', {
    incidentId: props.incident.incidentId,
    expectedIncidentVersion: version.value,
    sessionId: sessionId.value.trim() || null,
    title: title.value.trim(),
    solutionProposal: proposal.value.trim(),
    assigneeId: assignee.value,
    purpose: 'PRIMARY',
    riskLevel: risk.value,
  })
  if (result) {
    if (signal.aborted) return
    await refresh()
    if (signal.aborted) return
    await selectApproval(result.approvalId)
    if (signal.aborted) return
    notice.value = '申请已提交，待另一位具权人员审批；尚未创建工单。'
  }
}
async function selectApproval(id: string) {
  const current = ++selection
  executions.value = []
  selectedApproval.value = undefined
  selectedOrder.value = undefined
  history.value = []
  error.value = ''
  try {
    const api = createApi(props.authorization)
    const [value, attempts] = await Promise.all([
      api.request<Approval>('/approvals/' + encodeURIComponent(id), { signal: lifetime.signal }),
      api.request<typeof executions.value>('/approvals/' + encodeURIComponent(id) + '/executions', {
        signal: lifetime.signal,
      }),
    ])
    if (current !== selection || lifetime.signal.aborted) return
    selectedApproval.value = value
    executions.value = attempts
    const payload = value.approvedPayload ?? value.originalPayload
    decisionTitle.value = payload.title
    decisionProposal.value = payload.solutionProposal
    decisionAssignee.value = payload.assigneeId
    decisionReason.value = ''
  } catch (cause) {
    if (current === selection) handle(cause)
  }
}
async function decide(kind: 'APPROVE' | 'REJECT' | 'CANCEL') {
  const signal = lifetime.signal
  const current = selectedApproval.value
  if (!current || (kind === 'APPROVE' && current.errorCode === 'EVIDENCE_REVOKED')) return
  const payload: TicketPayload = {
    title: decisionTitle.value.trim(),
    solutionProposal: decisionProposal.value.trim(),
    assigneeId: decisionAssignee.value,
  }
  const result = await mutate<Approval>(
    '/approvals/' + encodeURIComponent(current.approvalId) + '/decisions',
    {
      action: kind,
      expectedVersion: current.version,
      reason: decisionReason.value.trim(),
      editedPayload: kind === 'APPROVE' ? payload : null,
    },
  )
  if (result) {
    if (signal.aborted) return
    await refresh()
    if (signal.aborted) return
    await selectApproval(result.approvalId)
    if (signal.aborted) return
    notice.value =
      kind === 'APPROVE'
        ? '已批准。需明确点击创建工单后才执行写入。'
        : kind === 'REJECT'
          ? '申请已驳回，未创建工单。'
          : '申请已取消。'
  }
}
async function executeApproval() {
  const signal = lifetime.signal
  const approval = selectedApproval.value
  if (!approval || !canExecute.value) return
  const result = await mutate<WorkOrder>('/work-orders', {
    approvalId: approval.approvalId,
    approvedVersion: approval.approvedVersion,
  })
  if (result) {
    if (signal.aborted) return
    await refresh()
    if (signal.aborted) return
    await selectOrder(result.workOrderId)
    if (signal.aborted) return
    notice.value = '工单已创建或返回已有工单；重复请求不会重复创建。'
  }
}
async function selectOrder(id: string) {
  const current = ++selection
  executions.value = []
  selectedOrder.value = undefined
  selectedApproval.value = undefined
  history.value = []
  error.value = ''
  try {
    const api = createApi(props.authorization)
    const [order, rows] = await Promise.all([
      api.request<WorkOrder>('/work-orders/' + encodeURIComponent(id), { signal: lifetime.signal }),
      api.request<WorkOrderHistory[]>('/work-orders/' + encodeURIComponent(id) + '/history', {
        signal: lifetime.signal,
      }),
    ])
    if (current !== selection || lifetime.signal.aborted) return
    if (order.incidentId !== props.incident.incidentId) {
      error.value = '工单不属于当前事件'
      return
    }
    selectedOrder.value = order
    history.value = rows
    action.value =
      order.allowedActions.find((item) =>
        ['ASSIGN', 'START', 'SUBMIT_FOR_VERIFICATION', 'RETURN_TO_PROGRESS'].includes(item),
      ) ?? ''
    actionAssignee.value = order.assigneeId
    actionReason.value = ''
    actualActions.value = order.actualActions ?? ''
    actionResult.value = order.actionResult ?? ''
    evidence.value = order.evidence ?? ''
    performedAt.value = ''
  } catch (cause) {
    if (current === selection) handle(cause)
  }
}
async function recoveryUpdated() {
  const signal = lifetime.signal
  const id = selectedOrder.value?.workOrderId
  emit('updated')
  await refresh()
  if (!signal.aborted && id) await selectOrder(id)
}
async function applyAction() {
  const signal = lifetime.signal
  const order = selectedOrder.value
  if (!order || !allowedActions.value.includes(action.value)) return
  const result = await mutate<WorkOrder>(
    '/work-orders/' + encodeURIComponent(order.workOrderId) + '/actions',
    {
      action: action.value,
      expectedVersion: order.version,
      reason: actionReason.value.trim(),
      assigneeId: actionAssignee.value || null,
      actualActions: actualActions.value.trim() || null,
      actionResult: actionResult.value.trim() || null,
      evidence: evidence.value.trim() || null,
      performedAt: performedAt.value ? new Date(performedAt.value).toISOString() : null,
    },
  )
  if (result) {
    if (signal.aborted) return
    await refresh()
    if (signal.aborted) return
    await selectOrder(result.workOrderId)
    if (signal.aborted) return
    notice.value = '工单流转已保存，尚未执行任何修复命令。'
  }
}
watch(
  [() => props.incident.incidentId, () => props.authorization],
  () => {
    lifetime.abort()
    lifetime = new AbortController()
    loader.dispose()
    clearSensitive()
    loader = createTicketLoader(
      props.authorization,
      (value) => {
        state.value = value
      },
      denied,
    )
    version.value = props.incident.version
    title.value = props.incident.title
    const signal = lifetime.signal
    void refresh().then(() => {
      if (!signal.aborted && props.workOrderId && state.value.capabilities)
        void selectOrder(props.workOrderId)
    })
  },
  { immediate: true },
)
watch(
  () => props.incident.version,
  (value) => {
    version.value = value
  },
)
onUnmounted(() => {
  lifetime.abort()
  clearInterval(clock)
  loader.dispose()
  selection++
  commands.clear()
})
</script>

<template>
  <section class="ticket-panel" aria-label="人工审批与工单">
    <header>
      <h3>人工审批与工单</h3>
      <el-button text class="text-button" :disabled="state.loading || saving" @click="refresh">
        刷新审批与工单
      </el-button>
    </header>
    <p class="muted">申请、批准、创建分别留痕。平台仅记录人工处置，不执行修复命令。</p>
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
      class="success-message"
      type="success"
      :title="notice"
      :closable="false"
      show-icon
      role="status"
    />
    <p v-if="state.loading" role="status">正在核对审批、工单与当前权限…</p>
    <el-skeleton v-if="state.loading" :rows="3" animated />
    <template v-if="state.capabilities">
      <el-form
        v-if="state.capabilities.canRequest"
        class="ticket-form"
        label-position="top"
        @submit.prevent="requestApproval"
      >
        <h4>提交工单草案</h4>
        <p class="muted">
          {{ incident.service }} · {{ incident.environment }} · 事件版本
          {{ version }}。本人提交的申请需由另一位具权人员审批。
        </p>
        <el-form-item label="工单标题">
          <el-input v-model="title" required maxlength="200" />
        </el-form-item>
        <el-form-item label="建议处置方案">
          <el-input
            v-model="proposal"
            type="textarea"
            :rows="3"
            required
            maxlength="4000"
            show-word-limit
          />
        </el-form-item>
        <div class="ticket-grid">
          <el-form-item label="工单责任人">
            <el-select v-model="assignee" placeholder="选择责任人" required>
              <el-option
                v-for="user in state.capabilities.assignees"
                :key="user"
                :label="user"
                :value="user"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="风险等级">
            <el-select v-model="risk">
              <el-option label="低" value="LOW" />
              <el-option label="中" value="MEDIUM" />
              <el-option label="高" value="HIGH" />
            </el-select>
          </el-form-item>
        </div>
        <el-form-item label="来源诊断 Session（可选）">
          <el-input v-model="sessionId" maxlength="36" />
        </el-form-item>
        <el-button
          type="primary"
          native-type="submit"
          :disabled="saving || state.loading || !proposal.trim() || !assignee"
        >
          {{ saving ? '正在提交…' : '提交审批申请' }}
        </el-button>
      </el-form>
      <div class="ticket-grid ticket-lists">
        <section>
          <h4>审批申请</h4>
          <p v-if="!state.approvals.length" class="muted">暂无审批申请</p>
          <el-button
            v-for="approval in state.approvals"
            :key="approval.approvalId"
            class="record-button"
            :disabled="saving"
            @click="selectApproval(approval.approvalId)"
          >
            <strong>{{ approval.originalPayload.title }}</strong
            ><span>{{ ticketStatusLabel(approval.status) }} · {{ approval.requestedBy }}</span>
          </el-button>
        </section>
        <section>
          <h4>关联工单</h4>
          <p v-if="!state.orders.length" class="muted">暂无关联工单</p>
          <el-button
            v-for="order in state.orders"
            :key="order.workOrderId"
            class="record-button"
            :disabled="saving"
            @click="selectOrder(order.workOrderId)"
          >
            <strong>{{ order.title }}</strong
            ><span>{{ order.orderNo }} · {{ ticketStatusLabel(order.status) }}</span>
          </el-button>
        </section>
      </div>
      <section v-if="selectedApproval" class="ticket-detail" aria-label="审批详情">
        <h4>审批详情 · {{ ticketStatusLabel(selectedApproval.status) }}</h4>
        <p class="muted">
          {{ selectedApproval.approvalId }} · 申请人 {{ selectedApproval.requestedBy }} · 到期
          {{ formatTime(selectedApproval.expiresAt) }} · 风险等级
          {{
            { LOW: '低', MEDIUM: '中', HIGH: '高' }[selectedApproval.riskLevel] ??
            selectedApproval.riskLevel
          }}
        </p>
        <p>
          执行状态：{{
            ticketStatusLabel(selectedApproval.executionStatus)
          }}。批准不代表工单已创建。
        </p>
        <div class="ticket-grid">
          <div>
            <h5>原始建议</h5>
            <strong>{{ selectedApproval.originalPayload.title }}</strong>
            <p class="preserve">{{ selectedApproval.originalPayload.solutionProposal }}</p>
            <small>责任人：{{ selectedApproval.originalPayload.assigneeId }}</small>
          </div>
          <div v-if="selectedApproval.approvedPayload">
            <h5>最终批准内容</h5>
            <strong>{{ selectedApproval.approvedPayload.title }}</strong>
            <p class="preserve">{{ selectedApproval.approvedPayload.solutionProposal }}</p>
            <small>责任人：{{ selectedApproval.approvedPayload.assigneeId }}</small>
          </div>
        </div>
        <h5>执行尝试记录</h5>
        <p v-if="!executions.length" class="muted">尚无工单创建尝试，审批不会自动创建工单。</p>
        <el-timeline v-else class="ticket-history">
          <el-timeline-item
            v-for="attempt in executions"
            :key="attempt.executionId"
            :timestamp="formatTime(attempt.occurredAt)"
          >
            <strong>{{ ticketStatusLabel(attempt.status) }}</strong>
            <p v-if="attempt.errorCode">{{ ticketErrorMessage({ code: attempt.errorCode }) }}</p>
            <small>{{ attempt.requestedBy }} · {{ formatTime(attempt.occurredAt) }}</small>
            <p v-if="attempt.workOrderId">工单 {{ attempt.workOrderId }}</p>
          </el-timeline-item>
        </el-timeline>
        <p v-if="selectedApproval.reason" class="preserve">
          审批说明：{{ selectedApproval.reason }}
        </p>
        <el-alert
          v-if="selectedApproval.errorCode"
          type="error"
          :title="ticketErrorMessage({ code: selectedApproval.errorCode })"
          :closable="false"
          show-icon
          role="alert"
        />
        <el-form
          v-if="canApprove || canCancel"
          class="ticket-form"
          label-position="top"
          @submit.prevent="decide('APPROVE')"
        >
          <template v-if="canApprove && selectedApproval.errorCode !== 'EVIDENCE_REVOKED'">
            <el-form-item label="批准标题">
              <el-input v-model="decisionTitle" required maxlength="200" />
            </el-form-item>
            <el-form-item label="批准处置方案">
              <el-input
                v-model="decisionProposal"
                type="textarea"
                :rows="3"
                required
                maxlength="4000"
                show-word-limit
              />
            </el-form-item>
            <el-form-item label="批准责任人">
              <el-select v-model="decisionAssignee" required>
                <el-option
                  v-for="user in state.capabilities.assignees"
                  :key="user"
                  :label="user"
                  :value="user"
                />
              </el-select>
            </el-form-item>
          </template>
          <el-form-item label="审批或取消说明">
            <el-input
              v-model="decisionReason"
              type="textarea"
              :rows="2"
              required
              maxlength="1500"
              show-word-limit
            />
          </el-form-item>
          <div class="ticket-buttons">
            <el-button
              v-if="canApprove && selectedApproval.errorCode !== 'EVIDENCE_REVOKED'"
              type="primary"
              native-type="submit"
              :disabled="saving || !decisionReason.trim()"
            >
              批准申请
            </el-button>
            <el-button
              v-if="canApprove"
              :disabled="saving || !decisionReason.trim()"
              @click="decide('REJECT')"
            >
              驳回申请
            </el-button>
            <el-button
              v-if="canCancel"
              :disabled="saving || !decisionReason.trim()"
              @click="decide('CANCEL')"
            >
              取消申请
            </el-button>
          </div>
        </el-form>
        <p v-else-if="selectedApproval.status === 'PENDING'" class="muted">
          当前账号不能审批此申请；本人提交的申请需另一位具权人员确认。
        </p>
        <el-button v-if="canExecute" type="primary" :disabled="saving" @click="executeApproval">
          {{ saving ? '正在创建…' : '创建工单' }}
        </el-button>
        <el-button
          v-if="selectedApproval.workOrderId"
          text
          class="text-button"
          @click="selectOrder(selectedApproval.workOrderId)"
        >
          查看已关联工单
        </el-button>
      </section>
      <section v-if="selectedOrder" class="ticket-detail" aria-label="工单详情">
        <h4>{{ selectedOrder.orderNo }} · {{ selectedOrder.title }}</h4>
        <p>
          {{ ticketStatusLabel(selectedOrder.status) }} · 责任人 {{ selectedOrder.assigneeId }} ·
          版本 {{ selectedOrder.version }}
        </p>
        <p class="preserve">{{ selectedOrder.solutionProposal }}</p>
        <p class="muted">
          无有效恢复验证时不能标记恢复或关闭。等待验证代表已记录人工处置，尚未确认恢复。
        </p>
        <el-form
          v-if="allowedActions.length"
          class="ticket-form"
          label-position="top"
          @submit.prevent="applyAction"
        >
          <el-form-item label="流转动作">
            <el-select v-model="action">
              <el-option
                v-for="next in allowedActions"
                :key="next"
                :label="ticketActionLabel(next)"
                :value="next"
              />
            </el-select>
          </el-form-item>
          <el-form-item v-if="action === 'ASSIGN'" label="指派责任人">
            <el-select v-model="actionAssignee" required>
              <el-option
                v-for="user in state.capabilities.assignees"
                :key="user"
                :label="user"
                :value="user"
              />
            </el-select>
          </el-form-item>
          <template v-if="action === 'SUBMIT_FOR_VERIFICATION'">
            <el-form-item label="实际修复措施">
              <el-input
                v-model="actualActions"
                type="textarea"
                :rows="3"
                required
                maxlength="4000"
                show-word-limit
              />
            </el-form-item>
            <el-form-item label="实际执行结果">
              <el-input
                v-model="actionResult"
                type="textarea"
                :rows="2"
                required
                maxlength="4000"
                show-word-limit
              />
            </el-form-item>
            <el-form-item label="处置证据">
              <el-input
                v-model="evidence"
                type="textarea"
                :rows="2"
                required
                maxlength="4000"
                show-word-limit
              />
            </el-form-item>
            <el-form-item label="实际执行时间">
              <el-date-picker
                v-model="performedAt"
                type="datetime"
                format="YYYY-MM-DDTHH:mm:ss"
                value-format="YYYY-MM-DDTHH:mm:ss"
                required
              />
            </el-form-item>
          </template>
          <el-form-item label="流转说明">
            <el-input
              v-model="actionReason"
              type="textarea"
              :rows="2"
              required
              maxlength="1500"
              show-word-limit
            />
          </el-form-item>
          <el-button type="primary" native-type="submit" :disabled="saving || !actionReason.trim()">
            保存工单流转
          </el-button>
        </el-form>
        <DispositionHistory
          :key="selectedOrder.workOrderId + ':' + selectedOrder.version"
          :work-order-id="selectedOrder.workOrderId"
          :authorization="authorization"
          @denied="denied"
        />
        <RecoveryPanel
          :key="selectedOrder.workOrderId + authorization"
          :incident="incident"
          :order="selectedOrder"
          :authorization="authorization"
          :can-manage="!!state.capabilities?.canApprove"
          @denied="denied"
          @updated="recoveryUpdated"
        />
        <RecoveryOverridePanel
          :key="'override' + selectedOrder.workOrderId + authorization"
          :incident="incident"
          :order="selectedOrder"
          :authorization="authorization"
          :can-execute="!!state.capabilities?.canExecute"
          @denied="denied"
          @updated="recoveryUpdated"
        />
        <h5>流转历史</h5>
        <el-timeline class="ticket-history">
          <el-timeline-item
            v-for="item in history"
            :key="item.historyId"
            :timestamp="formatTime(item.occurredAt)"
          >
            <strong
              >{{ ticketActionLabel(item.action) }} · {{ ticketStatusLabel(item.toStatus) }}</strong
            >
            <p>{{ item.reason }}</p>
            <small>{{ item.actorId }} · {{ formatTime(item.occurredAt) }}</small>
          </el-timeline-item>
        </el-timeline>
      </section>
    </template>
  </section>
</template>

<style scoped>
.ticket-panel {
  overflow-wrap: anywhere;
  padding-top: 18px;
}
header,
.ticket-buttons {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
h3 {
  font-size: 17px;
}
h4 {
  font-size: 14px;
  margin: 10px 0;
}
h5 {
  font-size: 13px;
  margin: 10px 0;
}
.muted {
  color: var(--ui-muted);
  font-size: 12px;
  line-height: 1.8;
}
.ticket-form {
  display: grid;
  gap: 12px;
  padding: 16px;
  background: var(--ui-fill);
  border: 1px solid var(--ui-line);
  border-radius: 10px;
  margin: 16px 0;
}
.ticket-form label {
  display: grid;
  gap: 6px;
  font-size: 12px;
  color: var(--ui-text);
}
.ticket-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}
.ticket-lists {
  margin: 20px 0;
}
.record-button {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  justify-content: flex-start;
  gap: 6px;
  text-align: left;
  width: 100%;
  height: auto;
  box-sizing: border-box;
  border: 1px solid var(--ui-border);
  border-radius: 7px;
  background: var(--ui-surface);
  padding: 12px;
  margin: 8px 0;
  overflow-wrap: anywhere;
  white-space: normal;
  line-height: 1.6;
}
.record-button :deep(span) {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  width: 100%;
  white-space: normal;
}
.record-button :deep(span > span) {
  font-size: 11px;
  color: var(--ui-muted);
}
.ticket-detail {
  border-top: 1px solid var(--ui-line);
  margin-top: 20px;
  padding-top: 15px;
  font-size: 13px;
}
.preserve {
  white-space: pre-wrap;
  line-height: 1.8;
}
.ticket-history {
  padding-left: 0;
  margin: 8px 0 0;
}
.ticket-history p {
  margin: 6px 0;
}
.ticket-history small {
  color: var(--ui-muted);
}
@media (max-width: 600px) {
  .ticket-grid {
    grid-template-columns: 1fr;
  }
}
</style>
