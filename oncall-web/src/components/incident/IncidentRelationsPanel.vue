<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, buildIncidentQuery, createApi, errorMessage } from '@/api/client'
import type { Identity } from '@/utils/management'
import { formatTime } from '@/utils/presentation'
import type { Incident, IncidentPage, IncidentRelation, IncidentRelationPage } from '@/types'

const props = defineProps<{ incident: Incident; authorization: string }>()
const emit = defineEmits<{ expired: []; changed: []; openIncident: [id: string] }>()
const api = createApi(props.authorization)
const lifetime = new AbortController()
const { signal } = lifetime
const pageSize = 20
const base = '/incidents/' + encodeURIComponent(props.incident.incidentId) + '/relations'
const relations = ref<IncidentRelationPage>()
const candidates = ref<IncidentPage>()
const requestedCandidatePage = ref(1)
const canWrite = ref(false)
const identityLoaded = ref(false)
const loadingRelations = ref(false)
const loadingCandidates = ref(false)
const saving = ref(false)
const relationError = ref('')
const candidateError = ref('')
const permissionError = ref('')
const submitError = ref('')
const success = ref('')
const adding = ref(false)
const targetId = ref('')
const linkReason = ref('')
const unlinkId = ref('')
const unlinkReason = ref('')
let attemptedLink: { targetIncidentId: string; reason: string; key: string } | undefined
const eligible = computed(() =>
  (candidates.value?.items ?? []).filter(
    (candidate) => candidate.incidentId !== props.incident.incidentId,
  ),
)
const candidateOptions = computed(() =>
  eligible.value.map((candidate) => ({
    value: candidate.incidentId,
    label: `${candidate.title} · ${candidate.service} · ${candidate.incidentId}`,
  })),
)

function report(cause: unknown, show: (message: string) => void): void {
  if (signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) emit('expired')
  else show(errorMessage(cause))
}

async function loadPermission(): Promise<void> {
  permissionError.value = ''
  try {
    const identity = await api.request<Identity>('/auth/me', { signal })
    canWrite.value = identity.permissions?.includes('incident:write') ?? false
    identityLoaded.value = true
  } catch (cause) {
    report(cause, (message) => (permissionError.value = message))
  }
}

async function loadRelations(page = relations.value?.page ?? 1): Promise<void> {
  if (loadingRelations.value) return
  loadingRelations.value = true
  relationError.value = ''
  try {
    const result = await api.request<IncidentRelationPage>(
      `${base}?page=${page}&size=${pageSize}&history=false`,
      { signal },
    )
    const lastPage = Math.max(1, Math.ceil(result.total / result.size))
    relations.value =
      page > lastPage
        ? await api.request<IncidentRelationPage>(
            `${base}?page=${lastPage}&size=${pageSize}&history=false`,
            { signal },
          )
        : result
  } catch (cause) {
    report(cause, (message) => (relationError.value = message))
  } finally {
    loadingRelations.value = false
  }
}

async function loadCandidates(page = 1): Promise<void> {
  if (!canWrite.value || loadingCandidates.value) return
  loadingCandidates.value = true
  requestedCandidatePage.value = page
  candidateError.value = ''
  const query = buildIncidentQuery({
    page,
    size: pageSize,
    environment: props.incident.environment,
    service: '',
    status: '',
    severity: '',
    assigneeId: '',
    unassigned: false,
    source: '',
    from: '',
    to: '',
  })
  try {
    candidates.value = await api.request<IncidentPage>('/incidents?' + query, { signal })
    targetId.value = ''
  } catch (cause) {
    report(cause, (message) => (candidateError.value = message))
  } finally {
    loadingCandidates.value = false
  }
}

function toggleAdd(): void {
  adding.value = !adding.value
  unlinkId.value = ''
  submitError.value = ''
  if (adding.value && !candidates.value) void loadCandidates()
}

function startUnlink(relationId: string): void {
  adding.value = false
  unlinkId.value = relationId
  unlinkReason.value = ''
  submitError.value = ''
}

async function submit(path: string, body: object, key?: string): Promise<boolean> {
  if (!canWrite.value || saving.value || loadingRelations.value) return false
  saving.value = true
  submitError.value = ''
  success.value = ''
  try {
    await api.request<IncidentRelation>(path, {
      method: 'POST',
      headers: key ? { 'Idempotency-Key': key } : undefined,
      body: JSON.stringify(body),
      signal,
    })
    if (signal.aborted) return false
    emit('changed')
    await loadRelations()
    return true
  } catch (cause) {
    report(cause, (message) => (submitError.value = message))
    return false
  } finally {
    saving.value = false
  }
}

async function link(): Promise<void> {
  const reason = linkReason.value.trim()
  const targetIncidentId = targetId.value
  if (!reason || !eligible.value.some((candidate) => candidate.incidentId === targetIncidentId))
    return
  if (attemptedLink?.targetIncidentId !== targetIncidentId || attemptedLink.reason !== reason) {
    attemptedLink = { targetIncidentId, reason, key: crypto.randomUUID() }
  }
  if (await submit(base, { targetIncidentId, reason }, attemptedLink.key)) {
    adding.value = false
    targetId.value = ''
    linkReason.value = ''
    attemptedLink = undefined
    success.value = '已关联事件'
  }
}

async function unlink(): Promise<void> {
  const reason = unlinkReason.value.trim()
  if (!unlinkId.value || !reason) return
  if (await submit(`${base}/${encodeURIComponent(unlinkId.value)}/unlink`, { reason })) {
    unlinkId.value = ''
    unlinkReason.value = ''
    success.value = '已解除关联'
  }
}

function refresh(): void {
  if (saving.value) return
  void loadRelations()
  if (permissionError.value) void loadPermission()
}
defineExpose({ refresh })
onMounted(() => {
  void loadRelations()
  void loadPermission()
})
onUnmounted(() => lifetime.abort())
</script>

<template>
  <section class="relations-panel" aria-label="事件关联列表">
    <el-alert
      v-if="permissionError"
      type="error"
      :title="'无法确认操作权限。' + permissionError"
      :closable="false"
      show-icon
    />
    <p v-else-if="identityLoaded && !canWrite">当前账号仅可查看关联事件</p>
    <el-button v-if="canWrite" text type="primary" :disabled="saving" @click="toggleAdd">
      {{ adding ? '取消新增' : '新增关联' }}
    </el-button>
    <el-alert
      v-if="submitError"
      type="error"
      :title="submitError"
      :closable="false"
      show-icon
    />
    <el-alert v-if="success" role="status" type="success" :title="success" :closable="false" show-icon />

    <el-form v-if="adding && canWrite" class="relation-form" label-position="top" @submit.prevent="link">
      <div v-if="loadingCandidates" class="state-block">
        <el-skeleton :rows="2" animated />
      </div>
      <el-alert v-if="candidateError" type="error" :closable="false" show-icon>
        <template #title>
          {{ candidateError }}
          <el-button text type="primary" @click="loadCandidates(requestedCandidatePage)">
            重试加载候选
          </el-button>
        </template>
      </el-alert>
      <el-form-item label="对端事件">
        <el-select
          v-model="targetId"
          placeholder="请选择同环境事件"
          :disabled="loadingCandidates || saving || !eligible.length"
        >
          <el-option
            v-for="candidate in candidateOptions"
            :key="candidate.value"
            :label="candidate.label"
            :value="candidate.value"
          />
        </el-select>
      </el-form-item>
      <p v-if="candidates && !eligible.length && !loadingCandidates">本页没有可选事件</p>
      <div v-if="candidates && candidates.total > candidates.size" class="relation-pagination">
        <el-pagination
          layout="prev, pager, next"
          :total="candidates.total"
          :page-size="candidates.size"
          :current-page="candidates.page"
          :disabled="loadingCandidates || saving"
          prev-text="候选上一页"
          next-text="候选下一页"
          @current-change="loadCandidates"
        />
      </div>
      <el-form-item label="关联理由">
        <el-input v-model="linkReason" type="textarea" :rows="2" :disabled="saving" />
      </el-form-item>
      <el-button
        type="primary"
        native-type="submit"
        :disabled="
          saving || loadingRelations || loadingCandidates || !targetId || !linkReason.trim()
        "
      >
        确认关联
      </el-button>
    </el-form>

    <el-alert
      v-if="relationError"
      type="error"
      :title="'无法刷新关联事件。' + relationError"
      :closable="false"
      show-icon
    />
    <div v-if="loadingRelations" class="state-block"><el-skeleton :rows="3" animated /></div>
    <el-empty
      v-else-if="relations && !relations.items.length"
      description="暂无关联事件"
      :image-size="64"
    />
    <ul v-if="relations?.items.length" class="relation-list">
      <li v-for="relation in relations.items" :key="relation.relationId">
        <el-button
          text
          type="primary"
          class="incident-link"
          :disabled="saving"
          @click="emit('openIncident', relation.otherIncident.incidentId)"
        >
          {{ relation.otherIncident.title }}
        </el-button>
        <p>{{ relation.otherIncident.service }} · {{ relation.otherIncident.incidentId }}</p>
        <template v-if="relation.automatic">
          <p>
            <strong>疑似主故障：</strong>
            {{
              relation.automatic.primaryIncidentId === incident.incidentId
                ? incident.title + '（当前事件）'
                : relation.otherIncident.title
            }}
            →
            {{
              relation.automatic.primaryIncidentId === incident.incidentId
                ? relation.otherIncident.title
                : incident.title
            }}
          </p>
          <p>
            <strong>{{ relation.automatic.suppressionActive ? '通知抑制生效' : '通知抑制未生效' }}</strong>
            <span v-if="relation.automatic.notificationKinds.length">
              · {{ relation.automatic.notificationKinds.join('、') }}
            </span>
          </p>
          <p>
            规则 {{ relation.automatic.ruleId }}（版本 {{ relation.automatic.ruleVersion }}）
            · 发生时间差 {{ relation.automatic.deltaMillis }} 毫秒
          </p>
        </template>
        <p>{{ relation.reason }}</p>
        <p>{{ relation.createdBy }} · {{ formatTime(relation.createdAt) }}</p>
        <template v-if="canWrite">
          <el-form
            v-if="unlinkId === relation.relationId"
            class="relation-form"
            label-position="top"
            @submit.prevent="unlink"
          >
            <el-form-item label="解除关联理由">
              <el-input v-model="unlinkReason" type="textarea" :rows="2" :disabled="saving" />
            </el-form-item>
            <el-space>
              <el-button
                type="primary"
                native-type="submit"
                :disabled="saving || loadingRelations || !unlinkReason.trim()"
              >
                确认解除关联
              </el-button>
              <el-button :disabled="saving" @click="startUnlink('')">取消</el-button>
            </el-space>
          </el-form>
          <el-button
            v-else
            text
            type="primary"
            :disabled="saving"
            @click="startUnlink(relation.relationId)"
          >
            解除关联
          </el-button>
        </template>
      </li>
    </ul>
    <div v-if="relations && relations.total > relations.size" class="relation-pagination">
      <el-pagination
        layout="prev, pager, next"
        :total="relations.total"
        :page-size="relations.size"
        :current-page="relations.page"
        :disabled="loadingRelations || saving"
        @current-change="loadRelations"
      />
    </div>
  </section>
</template>

<style scoped>
.relations-panel {
  display: grid;
  justify-items: start;
  gap: 12px;
  padding: 20px 30px;
  overflow-wrap: anywhere;
}
.relation-form,
.relation-list {
  display: grid;
  gap: 10px;
  width: 100%;
  min-width: 0;
}
.relation-list {
  list-style: none;
  padding: 0;
  margin: 0;
}
.relation-list li {
  border: 1px solid var(--ui-line);
  border-radius: 8px;
  padding: 12px;
}
.relation-pagination {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.state-block {
  padding: 8px 0;
}
</style>
