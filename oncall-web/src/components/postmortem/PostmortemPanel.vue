<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ApiError, createApi } from '@/api/client'
import { formatTime } from '@/utils/presentation'
import { createTicketCommand } from '@/api/tickets'
import type { TicketCommand } from '@/api/tickets'
import {
  canGeneratePostmortem,
  canReviewRevision,
  createPostmortemLoader,
  indexStatusLabel,
  postmortemActionStatuses,
  postmortemErrorMessage,
  postmortemStatusLabel,
  publicationLabel,
  validPostmortem,
} from '@/api/postmortem'
import type { Postmortem, PostmortemContent, PostmortemState } from '@/api/postmortem'
import type { Incident } from '@/types'
const props = defineProps<{ incident: Incident; authorization: string }>()
const emit = defineEmits<{ updated: []; expired: [] }>()
const emptyContent = (): PostmortemContent => ({
  title: '',
  summary: '',
  rootCause: '',
  rootCauseConfirmed: false,
  impact: '',
  actualActions: '',
  recoverySummary: '',
  limitations: '',
  actionItems: '',
  actionRegister: [],
})
function copyContent(source: PostmortemContent): PostmortemContent {
  return {
    ...source,
    actionRegister: (source.actionRegister ?? []).map((item) => ({ ...item })),
  }
}
let lifetime = new AbortController(),
  selection = 0
const state = ref<PostmortemState>({
  loading: false,
  items: [],
  username: '',
  canReview: false,
  error: '',
})
const selected = ref<Postmortem>(),
  content = ref(emptyContent()),
  reason = ref(''),
  error = ref(''),
  notice = ref(''),
  saving = ref(false),
  version = ref(props.incident.version)
const revisions = ref<unknown[]>([])
const commands = new Map<string, TicketCommand<unknown>>()
const openedPanels = ref<string[]>([])
const actionStatusOptions = computed(() =>
  postmortemActionStatuses.map(([value, label]) => ({ value, label })),
)
function clear() {
  selection++
  selected.value = undefined
  revisions.value = []
  content.value = emptyContent()
  reason.value = ''
  notice.value = ''
  saving.value = false
  commands.clear()
  state.value = { loading: false, items: [], username: '', canReview: false, error: '' }
}
function denied(cause: ApiError) {
  lifetime.abort()
  clear()
  error.value = postmortemErrorMessage(cause)
  if (cause.status === 401) emit('expired')
}
function handle(cause: unknown) {
  if (lifetime.signal.aborted) return
  if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) denied(cause)
  else error.value = postmortemErrorMessage(cause)
}
function makeLoader() {
  return createPostmortemLoader(
    props.authorization,
    (value) => {
      state.value = value
    },
    denied,
  )
}
let loader = makeLoader()
const author = computed(() => selected.value?.authorId === state.value.username)
const editable = computed(
  () => author.value && ['DRAFT', 'CHANGES_REQUESTED'].includes(selected.value?.status ?? ''),
)
const reviewable = computed(() =>
  selected.value
    ? canReviewRevision(
        selected.value.status,
        selected.value.authorId,
        state.value.username,
        state.value.canReview,
      )
    : false,
)
const canGenerate = computed(
  () => canGeneratePostmortem(props.incident.status) && !state.value.loading && !saving.value,
)
const canPublish = computed(() => state.value.canReview && selected.value?.status === 'APPROVED')
const canWithdraw = computed(
  () => !!selected.value && state.value.canReview && selected.value.status !== 'WITHDRAWN',
)
const canRevise = computed(
  () =>
    !!selected.value &&
    author.value &&
    ['PUBLISHED', 'APPROVED', 'WITHDRAWN'].includes(selected.value.status),
)
const canRetry = computed(
  () =>
    !!selected.value &&
    state.value.canReview &&
    selected.value.status === 'PUBLISHED' &&
    ['FAILED', 'WAITING_CONFIGURATION'].includes(selected.value.indexStatus ?? ''),
)
const indexing = computed(
  () =>
    !!selected.value &&
    selected.value.status === 'PUBLISHED' &&
    ['PENDING', 'CHUNKING', 'INDEXING'].includes(selected.value.indexStatus ?? ''),
)
async function refresh() {
  const signal = lifetime.signal,
    current = selection,
    id = props.incident.incidentId,
    authorization = props.authorization
  const selectedId = selected.value?.postmortemId
  await loader.load(id, signal)
  if (signal.aborted || current !== selection) return
  if (selectedId) {
    const refreshed = state.value.items.find((item) => item.postmortemId === selectedId)
    selected.value = refreshed
    content.value = refreshed ? copyContent(refreshed.content) : emptyContent()
    revisions.value = []
  }
  try {
    const i = await createApi(authorization).request<Incident>(
      '/incidents/' + encodeURIComponent(id),
      { signal },
    )
    if (!signal.aborted && current === selection) version.value = i.version
  } catch (cause) {
    if (!signal.aborted && current === selection) handle(cause)
  }
}
async function choose(id: string) {
  const current = ++selection,
    signal = lifetime.signal
  selected.value = undefined
  revisions.value = []
  content.value = emptyContent()
  reason.value = ''
  error.value = ''
  try {
    const item = await createApi(props.authorization).request<unknown>(
      '/postmortems/' + encodeURIComponent(id),
      { signal },
    )
    if (signal.aborted || current !== selection) return
    if (!validPostmortem(item))
      throw new ApiError(200, 'INVALID_POSTMORTEM_RESPONSE', '复盘数据格式不正确')
    selected.value = item
    content.value = copyContent(item.content)
  } catch (cause) {
    if (!signal.aborted && current === selection) handle(cause)
  }
}
async function loadRevisions() {
  if (!selected.value) return
  const id = selected.value.postmortemId,
    current = selection,
    signal = lifetime.signal
  revisions.value = []
  try {
    const rows = await createApi(props.authorization).request<unknown>(
      '/postmortems/' + encodeURIComponent(id) + '/revisions',
      { signal },
    )
    if (signal.aborted || current !== selection || selected.value?.postmortemId !== id) return
    if (!Array.isArray(rows) || rows.length > 100)
      throw new ApiError(200, 'INVALID_POSTMORTEM_RESPONSE', '复盘版本记录格式不正确')
    revisions.value = rows
    openedPanels.value = ['revisions']
  } catch (cause) {
    if (!signal.aborted && current === selection) handle(cause)
  }
}
async function send(
  path: string,
  payload: unknown,
  method: 'POST' | 'PUT' = 'POST',
): Promise<Postmortem | undefined> {
  if (saving.value) return
  const signal = lifetime.signal
  saving.value = true
  error.value = ''
  notice.value = ''
  const identity = method + ':' + path + '\n' + JSON.stringify(payload)
  let command = commands.get(identity)
  if (!command) {
    command =
      method === 'POST'
        ? createTicketCommand(props.authorization, path, payload)
        : (() => {
            const key = crypto.randomUUID(),
              body = JSON.stringify(payload),
              api = createApi(props.authorization)
            return {
              send: (s?: AbortSignal) =>
                api.request(path, {
                  method: 'PUT',
                  headers: { 'Idempotency-Key': key },
                  body,
                  signal: s,
                }),
            }
          })()
    commands.set(identity, command)
  }
  try {
    const item = await command.send(signal)
    if (signal.aborted) return
    if (!validPostmortem(item))
      throw new ApiError(200, 'INVALID_POSTMORTEM_RESPONSE', '复盘数据格式不正确')
    commands.delete(identity)
    emit('updated')
    return item
  } catch (cause) {
    if (signal.aborted) return
    if (cause instanceof ApiError && cause.status === 409) {
      await refresh()
      if (!signal.aborted) error.value = postmortemErrorMessage(cause)
    } else handle(cause)
  } finally {
    if (!signal.aborted) saving.value = false
  }
}
async function showResult(item: Postmortem, message: string, signal: AbortSignal) {
  if (signal.aborted) return
  await refresh()
  if (signal.aborted) return
  await choose(item.postmortemId)
  if (signal.aborted) return
  notice.value = message
}
async function generate() {
  const signal = lifetime.signal
  const item = await send(
    '/incidents/' + encodeURIComponent(props.incident.incidentId) + '/postmortems',
    { expectedIncidentVersion: version.value },
  )
  if (item)
    await showResult(
      item,
      '已从真实事件记录生成模板草稿，请人工核实根因、影响与处置；草稿尚不可检索。',
      signal,
    )
}
function appendActionItem() {
  const register = (content.value.actionRegister ??= [])
  if (register.length >= 30) return
  register.push({ itemId: null, title: '', ownerId: '', dueDate: '', status: 'OPEN' })
}
function removeActionItem(index: number) {
  content.value.actionRegister?.splice(index, 1)
}
async function save() {
  if (!selected.value || !editable.value) return
  for (const item of content.value.actionRegister ?? []) {
    item.title = item.title.trim()
    item.ownerId = item.ownerId.trim()
  }
  const signal = lifetime.signal,
    item = await send(
      '/postmortems/' + encodeURIComponent(selected.value.postmortemId),
      { expectedVersion: selected.value.version, ...content.value },
      'PUT',
    )
  if (item) await showResult(item, '草稿已保存，修改内容需提交人工审核。', signal)
}
async function act(action: string) {
  if (!selected.value) return
  const signal = lifetime.signal,
    item = await send(
      '/postmortems/' + encodeURIComponent(selected.value.postmortemId) + '/actions',
      { action, expectedVersion: selected.value.version, reason: reason.value.trim() },
    )
  if (item)
    await showResult(
      item,
      action === 'PUBLISH'
        ? '发布已提交，索引READY之前内容不可用于诊断检索。'
        : action === 'WITHDRAW'
          ? '已撤回，后续检索应立即排除，向量清理可异步完成。'
          : action === 'REVISE'
            ? '已创建新的草稿版本，必须重新审核。'
            : '复盘动作已保存。',
      signal,
    )
}
let polling = false
const timer = setInterval(() => {
  if (!indexing.value || saving.value || polling || !selected.value || lifetime.signal.aborted)
    return
  const signal = lifetime.signal,
    id = selected.value.postmortemId,
    current = selection
  polling = true
  void (async () => {
    try {
      const item = await createApi(props.authorization).request<unknown>(
        '/postmortems/' + encodeURIComponent(id),
        { signal },
      )
      if (signal.aborted || current !== selection || selected.value?.postmortemId !== id) return
      if (!validPostmortem(item))
        throw new ApiError(200, 'INVALID_POSTMORTEM_RESPONSE', '复盘数据格式不正确')
      selected.value = item
      state.value = {
        ...state.value,
        items: state.value.items.map((value) =>
          value.postmortemId === item.postmortemId ? item : value,
        ),
      }
    } catch (cause) {
      if (!signal.aborted && current === selection) handle(cause)
    } finally {
      polling = false
    }
  })()
}, 3000)
watch(
  [() => props.incident.incidentId, () => props.authorization],
  () => {
    lifetime.abort()
    lifetime = new AbortController()
    loader.dispose()
    clear()
    error.value = ''
    version.value = props.incident.version
    loader = makeLoader()
    void refresh()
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
  loader.dispose()
  clearInterval(timer)
  commands.clear()
})
</script>
<template>
  <section class="postmortem-panel" aria-label="复盘审核与知识回灌">
    <header>
      <h3>复盘审核与知识回灌</h3>
      <el-button text type="primary" :disabled="saving || state.loading" @click="refresh">
        刷新复盘
      </el-button>
    </header>
    <p class="muted">
      草稿来自真实记录模板，根因与处置需人工核实。审核、发布和索引是独立阶段。已发布版本修订后，旧审核版本可保留检索资格，直到新版本索引就绪或全局撤回。
    </p>
    <el-alert v-if="error || state.error" type="error" :closable="false" show-icon>
      <template #title>{{ error || state.error }}</template>
    </el-alert>
    <el-alert v-if="notice" role="status" type="success" :title="notice" :closable="false" show-icon />
    <el-button type="primary" :disabled="!canGenerate" @click="generate">
      从事件记录生成复盘草稿
    </el-button>
    <p v-if="!canGeneratePostmortem(incident.status)" class="muted">
      事件恢复或关闭后才可生成复盘。
    </p>
    <div v-if="state.loading" class="state-block"><el-skeleton :rows="2" animated /></div>
    <div class="postmortem-list">
      <el-button
        v-for="item in state.items"
        :key="item.postmortemId"
        class="record-button"
        :disabled="saving"
        @click="choose(item.postmortemId)"
      >
        <span class="record-title">{{ item.content.title }}</span>
        <span class="record-meta"
          >第{{ item.revision }}版 · {{ postmortemStatusLabel(item.status) }} ·
          {{ publicationLabel(item.status, item.indexStatus) }}</span
        >
      </el-button>
    </div>
    <el-empty
      v-if="!state.loading && !state.items.length"
      description="暂无复盘；刷新只读取记录，不自动生成。"
      :image-size="64"
    />
    <template v-if="selected">
      <div class="revision-summary">
        <h4>第{{ selected.revision }}版 · {{ postmortemStatusLabel(selected.status) }}</h4>
        <p>
          {{ publicationLabel(selected.status, selected.indexStatus) }} ·
          {{ indexStatusLabel(selected.indexStatus) }}
        </p>
        <p class="muted">
          作者 {{ selected.authorId }} · 审核人 {{ selected.reviewerId || '尚未审核' }} · 版本
          {{ selected.version }}
        </p>
        <el-alert
          v-if="selected.errorCode"
          type="error"
          :title="postmortemErrorMessage({ code: selected.errorCode })"
          :closable="false"
          show-icon
        />
        <p v-if="selected.reviewReason" class="muted">审核说明：{{ selected.reviewReason }}</p>
        <el-descriptions v-if="selected.kbDocumentId" class="source-ids" :column="1" size="small">
          <el-descriptions-item label="关联知识文档">
            {{ selected.kbDocumentId }}
          </el-descriptions-item>
          <el-descriptions-item label="知识版本">
            {{ selected.kbVersionId || '尚未创建' }}
          </el-descriptions-item>
        </el-descriptions>
      </div>
      <el-form class="content-form" label-position="top" @submit.prevent="save">
        <el-form-item label="复盘标题">
          <el-input v-model="content.title" :readonly="!editable" maxlength="300" />
        </el-form-item>
        <el-form-item label="故障概述">
          <el-input
            v-model="content.summary"
            type="textarea"
            :readonly="!editable"
            maxlength="4000"
            :rows="3"
          />
        </el-form-item>
        <el-form-item label="根因与依据">
          <el-input
            v-model="content.rootCause"
            type="textarea"
            :readonly="!editable"
            maxlength="4000"
            :rows="3"
          />
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="content.rootCauseConfirmed" :disabled="!editable">
            我已人工核实根因；未勾选的内容仍为待验证假设
          </el-checkbox>
        </el-form-item>
        <el-form-item label="客户影响与时间范围">
          <el-input
            v-model="content.impact"
            type="textarea"
            :readonly="!editable"
            maxlength="4000"
            :rows="3"
          />
        </el-form-item>
        <el-form-item label="实际处置措施">
          <el-input
            v-model="content.actualActions"
            type="textarea"
            :readonly="!editable"
            maxlength="4000"
            :rows="3"
          />
        </el-form-item>
        <el-form-item label="恢复验证与结果">
          <el-input
            v-model="content.recoverySummary"
            type="textarea"
            :readonly="!editable"
            maxlength="4000"
            :rows="3"
          />
        </el-form-item>
        <el-form-item label="未确认事项与限制">
          <el-input
            v-model="content.limitations"
            type="textarea"
            :readonly="!editable"
            maxlength="4000"
            :rows="3"
          />
        </el-form-item>
        <el-form-item label="行动项、负责人及截止日期">
          <el-input
            v-model="content.actionItems"
            type="textarea"
            :readonly="!editable"
            maxlength="4000"
            :rows="3"
          />
        </el-form-item>
        <el-card shadow="never" class="action-register">
          <template #header>结构化行动项</template>
          <el-space direction="vertical" fill class="action-register-list">
            <el-card
              v-for="(item, index) in content.actionRegister"
              :key="item.itemId ?? index"
              shadow="never"
              role="group"
              :aria-label="'行动项 ' + (index + 1)"
            >
              <template #header>行动项 {{ index + 1 }}</template>
              <el-form-item label="内容">
                <el-input v-model="item.title" :readonly="!editable" maxlength="500" />
              </el-form-item>
              <el-form-item label="负责人账号">
                <el-input v-model="item.ownerId" :readonly="!editable" maxlength="100" />
              </el-form-item>
              <el-form-item label="截止日期">
                <el-date-picker
                  v-model="item.dueDate"
                  type="date"
                  value-format="YYYY-MM-DD"
                  :readonly="!editable"
                />
              </el-form-item>
              <el-form-item label="状态">
                <el-select v-model="item.status" :disabled="!editable">
                  <el-option
                    v-for="option in actionStatusOptions"
                    :key="option.value"
                    :label="option.label"
                    :value="option.value"
                  />
                </el-select>
              </el-form-item>
              <el-button
                v-if="editable"
                type="danger"
                plain
                :disabled="saving"
                @click="removeActionItem(index)"
              >
                移除此行动项
              </el-button>
            </el-card>
          </el-space>
          <el-button
            v-if="editable"
            class="add-action"
            :disabled="saving || (content.actionRegister?.length ?? 0) >= 30"
            @click="appendActionItem"
          >
            添加行动项
          </el-button>
        </el-card>
        <el-button v-if="editable" type="primary" native-type="submit" :disabled="saving">
          保存草稿
        </el-button>
      </el-form>
      <el-collapse v-model="openedPanels" class="source-snapshot">
        <el-collapse-item title="查看原始事件、工单、验证与时间线快照" name="snapshot">
          <pre>{{ JSON.stringify(selected.snapshot, null, 2) }}</pre>
        </el-collapse-item>
      </el-collapse>
      <div class="review-actions">
        <el-form label-position="top" @submit.prevent>
          <el-form-item label="操作或审核说明">
            <el-input
              v-model="reason"
              type="textarea"
              maxlength="1500"
              :rows="2"
              placeholder="说明核实依据、修改要求或撤回原因"
            />
          </el-form-item>
        </el-form>
        <p v-if="selected.status === 'IN_REVIEW' && author" class="muted">
          作者不能审核自己的版本，请另一位具权人员审核。
        </p>
        <el-space wrap class="button-row">
          <el-button
            v-if="editable"
            :disabled="saving || !reason.trim()"
            @click="act('SUBMIT')"
          >
            提交人工审核
          </el-button>
          <el-button
            v-if="reviewable"
            :disabled="saving || !reason.trim()"
            @click="act('APPROVE')"
          >
            批准当前版本
          </el-button>
          <el-button v-if="reviewable" :disabled="saving || !reason.trim()" @click="act('REJECT')">
            退回修改
          </el-button>
          <el-button
            v-if="canPublish"
            type="primary"
            :disabled="saving || !reason.trim()"
            @click="act('PUBLISH')"
          >
            发布并回灌知识
          </el-button>
          <el-button v-if="canRetry" :disabled="saving || !reason.trim()" @click="act('RETRY_INDEX')">
            重试知识索引
          </el-button>
          <el-button v-if="canRevise" :disabled="saving || !reason.trim()" @click="act('REVISE')">
            创建修订版本
          </el-button>
          <el-button v-if="canWithdraw" :disabled="saving || !reason.trim()" @click="act('WITHDRAW')">
            撤回全部修订与关联知识
          </el-button>
        </el-space>
      </div>
      <h4>版本与审核历史</h4>
      <el-button :disabled="saving" @click="loadRevisions">查看历史版本正文</el-button>
      <el-collapse v-if="revisions.length" v-model="openedPanels" class="source-snapshot">
        <el-collapse-item title="历史版本内容与审核摘要" name="revisions">
          <pre>{{ JSON.stringify(revisions, null, 2) }}</pre>
        </el-collapse-item>
      </el-collapse>
      <el-timeline v-if="selected.history.length" class="history">
        <el-timeline-item
          v-for="(entry, index) in selected.history"
          :key="entry.occurredAt + entry.action + index"
          :timestamp="entry.actorId + ' · ' + formatTime(entry.occurredAt)"
          placement="top"
        >
          <strong>第{{ entry.revision }}版 · {{ entry.action }}</strong>
          <p>{{ entry.reason }}</p>
        </el-timeline-item>
      </el-timeline>
    </template>
  </section>
</template>
<style scoped>
.postmortem-panel {
  padding-top: 16px;
  overflow-wrap: anywhere;
  min-width: 0;
  display: grid;
  gap: 12px;
}
header,
.button-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
h3,
h4 {
  margin: 0 0 12px;
}
.muted {
  font-size: 12px;
  color: var(--ui-muted);
  line-height: 1.8;
}
.state-block {
  padding: 8px 0;
}
.postmortem-list {
  display: grid;
  gap: 10px;
  margin: 6px 0;
}
.record-button {
  text-align: left;
  padding: 12px;
  border: 1px solid var(--ui-border);
  border-radius: 8px;
  background: var(--ui-surface);
  display: grid;
  gap: 7px;
  max-width: 100%;
  height: auto;
  white-space: normal;
}
.record-button :deep(> span) {
  display: block;
}
.record-meta {
  font-size: 12px;
  color: var(--ui-muted);
  font-weight: 400;
}
.content-form,
.review-actions {
  display: grid;
  gap: 14px;
  margin: 6px 0;
  padding: 16px;
  background: var(--ui-fill);
  border: 1px solid var(--ui-line);
  border-radius: 10px;
}
.action-register-list {
  width: 100%;
}
.add-action {
  margin-top: 12px;
}
.revision-summary {
  padding: 14px;
  border-top: 1px solid var(--ui-line);
}
.source-ids {
  font-size: 12px;
  margin-top: 8px;
}
.source-snapshot {
  font-size: 12px;
  margin: 6px 0;
}
.source-snapshot pre {
  max-height: 320px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  background: var(--ui-fill);
  padding: 12px;
}
.history {
  padding-left: 4px;
  font-size: 12px;
}
.history p {
  line-height: 1.7;
}
@media (max-width: 600px) {
  .content-form,
  .review-actions {
    padding: 12px;
  }
  .button-row {
    align-items: stretch;
  }
}
</style>
