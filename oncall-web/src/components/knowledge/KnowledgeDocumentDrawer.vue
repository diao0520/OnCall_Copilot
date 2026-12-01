<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { formatTime } from '@/utils/presentation'
import { documentTypes, knowledgeStates, vectorStates, vectorTaskTerminal } from '@/api/knowledge'
import type {
  KnowledgeChunk,
  KnowledgeDocument,
  RetrievalCapabilities,
  VectorIndex,
} from '@/api/knowledge'
const props = defineProps<{
  docId: string
  authorization: string
  canManage: boolean
  capabilities?: RetrievalCapabilities
}>()
const emit = defineEmits<{
  close: []
  updated: []
  unauthorized: []
  newVersion: [document: KnowledgeDocument]
}>()
const dialog = ref<HTMLDialogElement>()
const document = ref<KnowledgeDocument>()
const selectedVersion = ref('')
const chunks = ref<KnowledgeChunk[]>([])
const loading = ref(false),
  chunksLoading = ref(false),
  saving = ref(false)
const error = ref(''),
  success = ref(''),
  confirmDelete = ref(false)
const controller = new AbortController()
const api = createApi(props.authorization)
const current = computed(() =>
  document.value?.versions?.find((version) => version.versionId === selectedVersion.value),
)
const previousFocus =
  globalThis.document.activeElement instanceof HTMLElement
    ? globalThis.document.activeElement
    : null
const base = '/knowledge/documents/' + encodeURIComponent(props.docId)
const vectorIndex = ref<VectorIndex>()
const indexing = ref(false)
const vectorNote = ref('')
const versionOptions = computed(() =>
  (document.value?.versions ?? []).map((version) => ({
    value: version.versionId,
    label:
      `V${version.versionNo} · ${knowledgeStates[version.status] || version.status} · ` +
      (version.reviewStatus === 'PUBLISHED' ? '已发布' : '待审核') +
      (version.versionId === document.value?.activeVersionId ? ' · 当前生效' : ''),
  })),
)
const canPublish = computed(
  () =>
    props.canManage &&
    current.value?.status === 'CHUNKED' &&
    current.value.versionId !== document.value?.activeVersionId,
)
const indexDisabled = computed(
  () =>
    indexing.value ||
    (!!vectorIndex.value &&
      vectorIndex.value.status !== 'FAILED' &&
      vectorIndex.value.status !== 'DELETED'),
)
const indexLabel = computed(() =>
  indexing.value
    ? '正在提交索引…'
    : vectorIndex.value?.status === 'FAILED'
      ? '重试向量索引'
      : '建立向量索引',
)
let vectorTimer: ReturnType<typeof setTimeout> | undefined
let vectorRequest: AbortController | undefined
let vectorPollCount = 0
function stopVectorPolling(): void {
  if (vectorTimer) clearTimeout(vectorTimer)
  vectorTimer = undefined
  vectorRequest?.abort()
  vectorRequest = undefined
}
async function pollVectorIndex(indexId: string, versionId: string): Promise<void> {
  vectorRequest?.abort()
  const request = new AbortController()
  vectorRequest = request
  try {
    const result = await api.request<VectorIndex>(
      '/knowledge/vector-indexes/' + encodeURIComponent(indexId),
      {
        signal: AbortSignal.any([controller.signal, request.signal]),
      },
    )
    if (request.signal.aborted || versionId !== selectedVersion.value) return
    vectorIndex.value = result
    if (!vectorTaskTerminal(result.status)) {
      if (++vectorPollCount < 120)
        vectorTimer = setTimeout(() => void pollVectorIndex(indexId, versionId), 1000)
      else vectorNote.value = '任务仍在处理，可稍后手动刷新；不会重复提交索引。'
    }
  } catch (cause) {
    if (!request.signal.aborted) fail(cause)
  }
}
async function createVectorIndex(): Promise<void> {
  if (!document.value || !current.value || indexing.value || !props.capabilities?.vectorEnabled)
    return
  stopVectorPolling()
  indexing.value = true
  error.value = ''
  vectorNote.value = ''
  vectorPollCount = 0
  const versionId = current.value.versionId
  try {
    const result = await api.request<VectorIndex>(base + '/vector-index', {
      method: 'POST',
      body: JSON.stringify({ versionId, expectedVersion: document.value.version }),
      signal: controller.signal,
    })
    if (versionId !== selectedVersion.value) return
    vectorIndex.value = result
    await load()
    await pollVectorIndex(result.indexId, versionId)
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 409) {
      await load()
      error.value = '文档或索引状态已更新，请核对后重新操作。'
    } else fail(cause)
  } finally {
    indexing.value = false
  }
}
function refreshVectorIndex(): void {
  if (!vectorIndex.value) return
  stopVectorPolling()
  vectorPollCount = 0
  vectorNote.value = ''
  void pollVectorIndex(vectorIndex.value.indexId, vectorIndex.value.versionId)
}

function fail(cause: unknown): void {
  if (controller.signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
  else error.value = errorMessage(cause)
}
async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    document.value = await api.request<KnowledgeDocument>(base, { signal: controller.signal })
    const versions = document.value.versions ?? []
    const priorVersion = selectedVersion.value
    if (!versions.some((version) => version.versionId === selectedVersion.value))
      selectedVersion.value = document.value.latestVersionId ?? versions[0]?.versionId ?? ''
    if (priorVersion && priorVersion === selectedVersion.value) await loadChunks()
  } catch (cause) {
    fail(cause)
  } finally {
    loading.value = false
  }
}
let chunkRequest: AbortController | undefined
async function loadChunks(): Promise<void> {
  chunkRequest?.abort()
  chunks.value = []
  if (!selectedVersion.value) return
  const request = new AbortController()
  chunkRequest = request
  chunksLoading.value = true
  try {
    const result = await api.request<KnowledgeChunk[]>(
      base + '/versions/' + encodeURIComponent(selectedVersion.value) + '/chunks',
      { signal: AbortSignal.any([controller.signal, request.signal]) },
    )
    if (!request.signal.aborted) chunks.value = result
  } catch (cause) {
    if (!request.signal.aborted) fail(cause)
  } finally {
    if (!request.signal.aborted) chunksLoading.value = false
  }
}
async function publish(): Promise<void> {
  if (!document.value || !current.value || saving.value) return
  saving.value = true
  error.value = ''
  success.value = ''
  try {
    await api.request(base + '/publish', {
      method: 'POST',
      body: JSON.stringify({
        versionId: current.value.versionId,
        expectedVersion: document.value.version,
      }),
      signal: controller.signal,
    })
    success.value = '该版本已审核发布，可参与关键词检索'
    emit('updated')
    await load()
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 409) {
      await load()
      error.value = '文档已更新，请核对最新版本后重新操作。'
    } else fail(cause)
  } finally {
    saving.value = false
  }
}
async function remove(): Promise<void> {
  if (!document.value || !confirmDelete.value || saving.value) return
  saving.value = true
  try {
    await api.request(base + '?expectedVersion=' + document.value.version, {
      method: 'DELETE',
      signal: controller.signal,
    })
    emit('updated')
    emit('close')
  } catch (cause) {
    fail(cause)
  } finally {
    saving.value = false
  }
}
watch(selectedVersion, () => {
  stopVectorPolling()
  vectorIndex.value = undefined
  vectorNote.value = ''
  void loadChunks()
})
onMounted(() => {
  dialog.value?.showModal()
  void load()
})
onUnmounted(() => {
  stopVectorPolling()
  controller.abort()
  chunkRequest?.abort()
  previousFocus?.focus()
})
</script>
<template>
  <dialog
    ref="dialog"
    class="incident-dialog knowledge-dialog"
    aria-labelledby="knowledge-detail-title"
    @cancel.prevent="emit('close')"
    @click="
      (event) => {
        if (event.target === dialog) emit('close')
      }
    "
  >
    <div class="drawer-shell">
      <header class="drawer-header">
        <div>
          <span class="eyebrow">DOCUMENT & PROVENANCE</span>
          <h2 id="knowledge-detail-title">知识文档详情</h2>
        </div>
        <button class="close-button" aria-label="关闭文档详情" @click="emit('close')">×</button>
      </header>
      <el-alert
        v-if="error"
        class="drawer-message"
        type="error"
        :title="error"
        :closable="false"
        show-icon
      />
      <el-alert
v-if="success"
        role="status"
        class="drawer-message"
        type="success"
        :title="success"
        :closable="false"
        show-icon
      />
      <div v-if="loading && !document" class="state-block">
        <el-skeleton :rows="5" animated />
      </div>
      <template v-if="document">
        <section class="kb-detail-overview">
          <el-space wrap size="small" class="kb-badges">
            <el-tag effect="plain">
              {{ documentTypes[document.docType] || document.docType }}
            </el-tag>
            <el-tag type="info" effect="plain">{{ document.environment }}</el-tag>
            <el-tag type="info" effect="plain">
              {{ document.visibility === 'OWNER' ? '仅所有者' : '按服务范围授权' }}
            </el-tag>
          </el-space>
          <h3>{{ document.title }}</h3>
          <p class="kb-id">{{ document.docId }}</p>
          <el-descriptions class="detail-grid" :column="2" size="small" border>
            <el-descriptions-item label="服务">{{ document.service }}</el-descriptions-item>
            <el-descriptions-item label="所有者">{{ document.ownerId }}</el-descriptions-item>
            <el-descriptions-item label="组件">{{ document.component || '—' }}</el-descriptions-item>
            <el-descriptions-item label="适用版本">
              {{ document.versionRange || '未指定' }}
            </el-descriptions-item>
          </el-descriptions>
          <el-space wrap size="small" class="kb-badges">
            <el-tag v-for="tag in document.tags" :key="tag" size="small" effect="plain">
              # {{ tag }}
            </el-tag>
          </el-space>
          <p class="kb-boundary">
            {{
              props.capabilities?.vectorEnabled
                ? '向量服务已配置；切片完成、人工发布与向量索引就绪是独立状态。'
                : '当前提供 Markdown 切片和关键词检索；向量服务尚未配置。'
            }}
          </p>
          <el-button text type="primary" :disabled="loading" @click="load">刷新处理状态</el-button>
        </section>
        <section class="kb-detail-body">
          <div class="kb-section-title">
            <h3>版本与来源</h3>
            <el-button v-if="canManage" @click="emit('newVersion', document)">上传新版本</el-button>
          </div>
          <el-form-item label="查看版本" class="version-picker">
            <el-select v-model="selectedVersion" placeholder="选择版本">
              <el-option
                v-for="option in versionOptions"
                :key="option.value"
                :value="option.value"
                :label="option.label"
              />
            </el-select>
          </el-form-item>
          <template v-if="current">
            <el-space wrap size="small" class="kb-version-meta">
              <el-tag size="small" effect="plain">切片 {{ current.chunkCount }} 个</el-tag>
              <span>{{ formatTime(current.createdAt) }}</span>
            </el-space>
            <p class="kb-id">
              版本 ID：{{ current.versionId }}<br />SHA-256：{{ current.contentSha256 }}
            </p>
            <el-alert
              v-if="current.status === 'FAILED'"
              type="error"
              :closable="false"
              show-icon
              :title="'处理失败：' + (current.errorCode || '请检查文件内容后上传新版本')"
            />
            <el-button v-if="canPublish" type="primary" :loading="saving" @click="publish">
              {{ saving ? '正在提交…' : '审核并发布此版本' }}
            </el-button>
            <p v-if="current.reviewStatus !== 'PUBLISHED'" class="kb-help">
              草稿不会进入正式关键词检索；发布后以该版本替换当前有效版本。
            </p>
          </template>
          <section class="kb-vector-panel" aria-label="向量索引">
            <h3>向量索引</h3>
            <p v-if="!props.capabilities?.vectorEnabled" class="kb-help">
              服务未配置，暂不能建立向量索引。当前切片状态不会显示为向量 READY。
            </p>
            <template v-else>
              <p class="kb-help">
                {{ props.capabilities.embeddingModel || 'Embedding 模型' }} ·
                {{ props.capabilities.dimension ?? '未知' }} 维 ·
                {{ props.capabilities.modelRevision || '修订未提供' }}
              </p>
              <el-space v-if="vectorIndex" wrap size="small" class="kb-vector-status">
                <el-tag type="success" effect="light">
                  {{ vectorStates[vectorIndex.status] || vectorIndex.status }}
                </el-tag>
                <span v-if="vectorIndex.chunkCount !== undefined">
                  · {{ vectorIndex.chunkCount }} 个切片
                </span>
              </el-space>
              <el-alert
                v-if="vectorIndex?.errorCode"
                type="error"
                :closable="false"
                show-icon
                :title="'错误码：' + vectorIndex.errorCode"
              />
              <p v-if="vectorNote" class="kb-help">{{ vectorNote }}</p>
              <el-space wrap class="kb-heading-actions">
                <el-button
                  v-if="canManage && current?.status === 'CHUNKED'"
                  :disabled="indexDisabled"
                  @click="createVectorIndex"
                >
                  {{ indexLabel }}
                </el-button>
                <el-button v-if="vectorIndex" text type="primary" @click="refreshVectorIndex">
                  刷新向量状态
                </el-button>
              </el-space>
              <p class="kb-help">
                仅已发布的当前有效版本可参与正式检索；建立索引不会自动审核发布文档。
              </p>
            </template>
          </section>
          <h3 class="kb-chunk-heading">原文切片 <small>保留章节与行号</small></h3>
          <div v-if="chunksLoading" class="state-block"><el-skeleton :rows="2" animated /></div>
          <el-empty
            v-else-if="!chunks.length"
            description="该版本暂无切片。处理中的文档可稍后刷新。"
            :image-size="64"
          />
          <article v-for="chunk in chunks" :key="chunk.chunkId" class="kb-chunk">
            <header>
              <strong>{{ chunk.sectionTitle || '正文' }}</strong
              ><span>#{{ chunk.chunkNo }} · 第 {{ chunk.startLine }}—{{ chunk.endLine }} 行</span>
            </header>
            <pre>{{ chunk.textContent }}</pre>
            <p class="kb-id">切片 ID：{{ chunk.chunkId }}</p>
          </article>
          <section v-if="canManage" class="kb-delete">
            <h3>移除文档</h3>
            <p>删除后立即从检索中隐藏，历史正文也不可继续访问。</p>
            <el-checkbox v-model="confirmDelete" class="kb-checkbox">
              确认删除此文档及其所有版本
            </el-checkbox>
            <el-button
              type="danger"
              plain
              :disabled="!confirmDelete || saving"
              class="kb-danger"
              @click="remove"
            >
              删除文档
            </el-button>
          </section>
        </section>
      </template>
    </div>
  </dialog>
</template>
