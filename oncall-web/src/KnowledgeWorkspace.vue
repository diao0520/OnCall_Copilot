<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from './api'
import KnowledgeDocumentDrawer from './KnowledgeDocumentDrawer.vue'
import {
  documentTypes,
  documentQuery,
  validateMarkdown,
  normalizeCapabilities,
  retrievalLabels,
} from './knowledge'
import type {
  KnowledgeDocument,
  KnowledgePage,
  KnowledgeSearch,
  KnowledgeUpload,
  RetrievalStrategy,
} from './knowledge'
import './styles/knowledge.css'
const props = defineProps<{ authorization: string; username: string }>()
const emit = defineEmits<{ unauthorized: [] }>()
const canManage = computed(() => props.username === 'admin')
const documents = ref<KnowledgeDocument[]>([]),
  total = ref(0),
  page = ref(1)
const service = ref(''),
  environment = ref(''),
  docType = ref(''),
  component = ref('')
const loading = ref(false),
  saving = ref(false),
  searching = ref(false)
const error = ref(''),
  success = ref(''),
  searchError = ref('')
const selected = ref(''),
  showUpload = ref(false),
  updating = ref<KnowledgeDocument>()
const uploadDialog = ref<HTMLDialogElement>()
const title = ref(''),
  type = ref<KnowledgeUpload['docType']>('RUNBOOK'),
  uploadService = ref(''),
  uploadEnvironment = ref('dev'),
  uploadComponent = ref(''),
  tags = ref(''),
  visibility = ref<'SCOPE' | 'OWNER'>('SCOPE'),
  versionRange = ref('')
const filename = ref(''),
  content = ref(''),
  fileError = ref('')
const query = ref(''),
  searchService = ref(''),
  searchEnvironment = ref('dev'),
  searchResults = ref<KnowledgeSearch>(),
  hasSearched = ref(false)
const capabilities = ref(normalizeCapabilities(null))
const capabilitiesNote = ref('')
const strategy = ref<RetrievalStrategy>('KEYWORD')
const allowFallback = ref(true)
async function loadCapabilities(): Promise<void> {
  try {
    capabilities.value = normalizeCapabilities(
      await api.request<unknown>('/knowledge/retrieval-capabilities', {
        signal: controller.signal,
      }),
    )
  } catch (cause) {
    if (controller.signal.aborted) return
    if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
    else capabilitiesNote.value = '检索能力暂不可读取，当前仅使用关键词。'
  }
}
const controller = new AbortController()
let listRequest: AbortController | undefined
const api = createApi(props.authorization)
const pages = computed(() => Math.max(1, Math.ceil(total.value / 20)))
function fail(cause: unknown, target: 'list' | 'search' = 'list'): void {
  if (controller.signal.aborted) return
  if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
  else if (target === 'search') searchError.value = errorMessage(cause)
  else error.value = errorMessage(cause)
}
async function load(nextPage = page.value): Promise<void> {
  listRequest?.abort()
  const current = new AbortController()
  listRequest = current
  loading.value = true
  error.value = ''
  try {
    const result = await api.request<KnowledgePage>(
      '/knowledge/documents?' +
        documentQuery({
          page: nextPage,
          service: service.value,
          environment: environment.value,
          docType: docType.value,
          component: component.value,
        }),
      { signal: AbortSignal.any([controller.signal, current.signal]) },
    )
    if (current.signal.aborted) return
    documents.value = result.items
    total.value = result.total
    page.value = nextPage
  } catch (cause) {
    if (!current.signal.aborted) fail(cause)
  } finally {
    if (!current.signal.aborted) loading.value = false
  }
}
async function chooseFile(event: Event): Promise<void> {
  fileError.value = ''
  filename.value = ''
  content.value = ''
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file) return
  if (file.size > 512 * 1024) {
    fileError.value = '文档不能超过 512 KB'
    return
  }
  try {
    const text = await file.text()
    const validation = validateMarkdown(file.name, text)
    if (validation) {
      fileError.value = validation
      return
    }
    filename.value = file.name
    content.value = text
    if (!title.value) title.value = file.name.replace(/\.md$/i, '')
  } catch {
    fileError.value = '无法读取文件，请重新选择'
  }
}
async function openUpload(document?: KnowledgeDocument): Promise<void> {
  updating.value = document
  title.value = document?.title ?? ''
  type.value = document?.docType ?? 'RUNBOOK'
  uploadService.value = document?.service ?? ''
  uploadEnvironment.value = document?.environment ?? 'dev'
  uploadComponent.value = document?.component ?? ''
  tags.value = document?.tags.join(', ') ?? ''
  visibility.value = document?.visibility ?? 'SCOPE'
  versionRange.value = document?.versionRange ?? ''
  filename.value = ''
  content.value = ''
  fileError.value = ''
  error.value = ''
  success.value = ''
  selected.value = ''
  showUpload.value = true
  await nextTick()
  uploadDialog.value?.showModal()
}
function closeUpload(): void {
  if (!saving.value) showUpload.value = false
}
async function upload(): Promise<void> {
  fileError.value = validateMarkdown(filename.value, content.value)
  if (fileError.value || saving.value) return
  saving.value = true
  error.value = ''
  const body: KnowledgeUpload & { expectedVersion?: number } = {
    title: title.value.trim(),
    docType: type.value,
    service: uploadService.value.trim(),
    environment: uploadEnvironment.value,
    component: uploadComponent.value.trim(),
    tags: tags.value
      .split(/[,，]/)
      .map((tag) => tag.trim())
      .filter(Boolean),
    visibility: visibility.value,
    filename: filename.value,
    content: content.value,
    versionRange: versionRange.value.trim(),
  }
  if (updating.value) {
    body.expectedVersion = updating.value.version
    body.effectiveFrom = updating.value.effectiveFrom ?? null
    body.effectiveTo = updating.value.effectiveTo ?? null
  }
  try {
    const path = updating.value
      ? '/knowledge/documents/' + encodeURIComponent(updating.value.docId) + '/versions'
      : '/knowledge/documents'
    const result = await api.request<{ docId: string; versionId: string; taskId: string }>(path, {
      method: 'POST',
      body: JSON.stringify(body),
      signal: controller.signal,
    })
    showUpload.value = false
    content.value = ''
    success.value = '文档已接收，正在处理。切片完成后需人工审核发布。'
    await load(1)
    selected.value = result.docId
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 409) {
      await load()
      error.value = '文档已更新或内容重复，请核对最新记录后重新提交。'
    } else fail(cause)
  } finally {
    saving.value = false
  }
}
async function search(): Promise<void> {
  if (!query.value.trim() || !searchService.value.trim() || searching.value) return
  searching.value = true
  searchError.value = ''
  searchResults.value = undefined
  hasSearched.value = true
  try {
    searchResults.value = await api.request<KnowledgeSearch>('/knowledge/search', {
      method: 'POST',
      body: JSON.stringify({
        query: query.value.trim(),
        service: searchService.value.trim(),
        environment: searchEnvironment.value,
        limit: 5,
        strategy: strategy.value,
        allowFallback: allowFallback.value,
      }),
      signal: controller.signal,
    })
  } catch (cause) {
    fail(cause, 'search')
  } finally {
    searching.value = false
  }
}
function documentUpdated(): void {
  searchResults.value = undefined
  hasSearched.value = false
  void load()
}
onMounted(() => {
  void load(1)
  void loadCapabilities()
})
onUnmounted(() => {
  controller.abort()
  listRequest?.abort()
})
</script>
<template>
  <main class="content knowledge-workspace">
    <section class="page-heading">
      <div>
        <span class="eyebrow">OPERATIONS KNOWLEDGE</span>
        <h1>知识库</h1>
        <p>沉淀排查经验，让每条引用都能追溯到文档、版本和原文。</p>
      </div>
      <div class="kb-heading-actions">
        <button class="secondary" :disabled="loading" @click="load()">刷新文档</button
        ><button v-if="canManage" class="primary" @click="openUpload()">＋ 上传 Markdown</button>
      </div>
    </section>
    <div class="kb-feature-note">
      <span class="kb-note-icon">▤</span>
      <div>
        <strong>先整理证据，再提供依据</strong>
        <p>
          {{
            capabilities.vectorEnabled
              ? '向量连接已配置；文档切片、审核发布与向量索引为独立步骤。'
              : '当前支持 Markdown 切片与关键词检索。切片完成不代表已发布；向量服务尚未配置。'
          }}
        </p>
      </div>
      <span class="kb-tag">{{
        capabilities.vectorEnabled ? 'VECTOR AVAILABLE' : 'KEYWORD_V1'
      }}</span>
    </div>
    <p v-if="success" role="status" class="success-message">{{ success }}</p>
    <section class="incident-panel kb-library" :aria-busy="loading">
      <div class="panel-heading">
        <div>
          <h2>
            文档资料 <span>{{ total }}</span>
          </h2>
          <p>按服务、环境和组件管理可核验的运维知识</p>
        </div>
        <span class="kb-tag">{{ canManage ? '知识管理员' : '授权只读' }}</span>
      </div>
      <form class="filters kb-filters" @submit.prevent="load(1)">
        <label>服务<input v-model="service" maxlength="120" placeholder="全部授权服务" /></label
        ><label
          >环境<select v-model="environment">
            <option value="">全部环境</option>
            <option v-for="env in ['dev', 'test', 'staging', 'prod']" :key="env" :value="env">
              {{ env }}
            </option>
          </select></label
        ><label
          >资料类型<select v-model="docType">
            <option value="">全部类型</option>
            <option v-for="(label, key) in documentTypes" :key="key" :value="key">
              {{ label }}
            </option>
          </select></label
        ><label>组件<input v-model="component" maxlength="120" placeholder="例如 MySQL" /></label
        ><button class="secondary" :disabled="loading">筛选文档</button>
      </form>
      <div v-if="error" class="error-banner" role="alert">{{ error }}</div>
      <div v-if="loading && !documents.length" class="empty-state" role="status">
        <span class="empty-icon spinning">◌</span>
        <h3>正在读取知识库</h3>
      </div>
      <div v-else-if="!documents.length && !error" class="empty-state">
        <span class="empty-icon">▤</span>
        <h3>暂无符合条件的文档</h3>
        <p>
          {{
            canManage ? '上传第一份操作手册，建立可追溯的排查依据。' : '当前授权范围内还没有文档。'
          }}
        </p>
      </div>
      <div v-else-if="documents.length" class="table-scroll">
        <table>
          <thead>
            <tr>
              <th>文档 / 类型</th>
              <th>服务 / 环境</th>
              <th>组件</th>
              <th>发布状态</th>
              <th>所有者</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="document in documents" :key="document.docId">
              <td>
                <button class="incident-link" @click="selected = document.docId">
                  {{ document.title }}</button
                ><span class="cell-subline">{{
                  documentTypes[document.docType] || document.docType
                }}</span>
              </td>
              <td>
                {{ document.service }}<span class="cell-subline">{{ document.environment }}</span>
              </td>
              <td>{{ document.component || '—' }}</td>
              <td>
                <span class="kb-state" :class="{ published: !!document.activeVersionId }">{{
                  document.activeVersionId ? '已发布版本可检索' : '待处理或审核'
                }}</span>
              </td>
              <td>{{ document.ownerId }}</td>
              <td>
                <button
                  class="text-button"
                  :aria-label="'查看文档：' + document.title"
                  @click="selected = document.docId"
                >
                  查看 ↗
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <footer class="table-footer">
        <span>共 {{ total }} 份文档 · 每页 20 条</span>
        <div>
          <button
            class="page-button"
            aria-label="知识库上一页"
            :disabled="page <= 1 || loading"
            @click="load(page - 1)"
          >
            ←</button
          ><span>{{ page }} / {{ pages }}</span
          ><button
            class="page-button"
            aria-label="知识库下一页"
            :disabled="page >= pages || loading"
            @click="load(page + 1)"
          >
            →
          </button>
        </div>
      </footer>
    </section>
    <section class="incident-panel kb-search">
      <div class="panel-heading">
        <div>
          <h2>知识检索预览</h2>
          <p>仅检索当前已发布、有效且有权限的文档切片</p>
        </div>
        <span class="kb-tag">{{ strategy === 'KEYWORD' ? '无模型调用' : '使用 Embedding' }}</span>
      </div>
      <div class="kb-retrieval-controls">
        <label
          >检索策略<select v-model="strategy" aria-label="检索策略">
            <option
              v-for="(label, key) in retrievalLabels"
              :key="key"
              :value="key"
              :disabled="!capabilities.availableStrategies.includes(key)"
            >
              {{ label }}
            </option>
          </select></label
        >
        <label class="kb-checkbox"
          ><input
            v-model="allowFallback"
            type="checkbox"
            :disabled="strategy === 'KEYWORD'"
          />向量服务不可用时允许退回关键词</label
        >
        <p v-if="!capabilities.vectorEnabled" class="kb-help">
          向量服务未配置；语义与混合检索暂不可选。
        </p>
        <p v-if="capabilitiesNote" class="kb-help">{{ capabilitiesNote }}</p>
        <p v-if="capabilities.vectorEnabled" class="kb-help">
          模型：{{ capabilities.embeddingModel || '未提供名称' }} ·
          {{ capabilities.dimension ?? '未知' }} 维 ·
          {{ capabilities.modelRevision || '未标明修订' }}
        </p>
      </div>
      <form class="kb-search-form" @submit.prevent="search">
        <label class="kb-question"
          >检索关键词<input
            v-model="query"
            required
            maxlength="500"
            placeholder="例如 HikariPool、连接池耗尽、HTTP 502" /></label
        ><label
          >检索服务<input
            v-model="searchService"
            required
            maxlength="120"
            placeholder="order-service" /></label
        ><label
          >检索环境<select v-model="searchEnvironment">
            <option v-for="env in ['dev', 'test', 'staging', 'prod']" :key="env" :value="env">
              {{ env }}
            </option>
          </select></label
        ><button class="primary" :disabled="searching">
          {{ searching ? '检索中…' : '检索知识' }}
        </button>
      </form>
      <p v-if="searchError" role="alert" class="error-message kb-search-feedback">
        {{ searchError }}
      </p>
      <p v-if="searchResults?.degraded" role="status" class="kb-degraded">
        {{ searchResults.strategy === 'KEYWORD_V1' ? '本次已降级为关键词检索' : '本次向量索引覆盖不完整' }}：{{ searchResults.degradedReason === 'PARTIAL_VECTOR_INDEX' ? '部分有效切片尚未建立当前模型的向量索引' : '向量路径暂不可用，可检查服务与索引状态' }}
      </p>
      <p v-if="searchResults" class="kb-help kb-search-feedback">
        实际策略：{{ searchResults.strategy
        }}<span v-if="searchResults.retrievalSessionId">
          · 检索记录：{{ searchResults.retrievalSessionId }}</span
        >
      </p>
      <div
        v-if="hasSearched && !searching && !searchError && !searchResults?.items.length"
        class="kb-search-empty"
      >
        没有找到当前范围内的匹配证据。可调整关键词，或检查文档是否已审核发布。
      </div>
      <div v-if="searchResults?.items.length" class="kb-results">
        <article v-for="hit in searchResults.items" :key="hit.chunkId" class="kb-hit">
          <div class="kb-section-title">
            <button class="incident-link" @click="selected = hit.docId">{{ hit.title }}</button
            ><span class="kb-tag">V{{ hit.versionNo }}</span>
          </div>
          <p>{{ hit.sectionTitle || '正文' }} · 第 {{ hit.startLine }}—{{ hit.endLine }} 行</p>
          <pre>{{ hit.textContent }}</pre>
          <p class="kb-id">引用：{{ hit.versionId }} / {{ hit.chunkId }}</p>
          <p class="kb-rank">
            得分 {{ hit.score }}<span v-if="hit.denseRank"> · 向量排名 {{ hit.denseRank }}</span
            ><span v-if="hit.keywordRank"> · 关键词排名 {{ hit.keywordRank }}</span>
          </p>
        </article>
        <p class="kb-help">排名是检索相关性排序，不是根因概率或 AI 置信度。</p>
      </div>
    </section>
    <KnowledgeDocumentDrawer
      v-if="selected"
      :key="selected"
      :doc-id="selected"
      :authorization="authorization"
      :can-manage="canManage"
      :capabilities="capabilities"
      @close="selected = ''"
      @updated="documentUpdated"
      @unauthorized="emit('unauthorized')"
      @new-version="openUpload"
    />
    <dialog
      v-if="showUpload"
      ref="uploadDialog"
      class="kb-upload-dialog"
      aria-labelledby="upload-title"
      @cancel.prevent="closeUpload"
    >
      <form @submit.prevent="upload">
        <header class="kb-section-title">
          <div>
            <span class="eyebrow">MARKDOWN INGESTION</span>
            <h2 id="upload-title">{{ updating ? '上传文档新版本' : '上传 Markdown 文档' }}</h2>
          </div>
          <button
            type="button"
            class="close-button"
            aria-label="关闭上传"
            :disabled="saving"
            @click="closeUpload"
          >
            ×
          </button>
        </header>
        <p class="kb-help">
          仅支持 .md，最多 512 KB / 200000 个字符；内容按纯文本处理，不执行文档中的命令。
        </p>
        <div class="kb-upload-grid">
          <label class="kb-wide"
            >文档标题<input
              v-model="title"
              required
              maxlength="300"
              :readonly="!!updating" /></label
          ><label
            >文档类型<select v-model="type" :disabled="!!updating">
              <option v-for="(label, key) in documentTypes" :key="key" :value="key">
                {{ label }}
              </option>
            </select></label
          ><label
            >可见范围<select v-model="visibility" :disabled="!!updating">
              <option value="SCOPE">按服务 / 环境授权</option>
              <option value="OWNER">仅所有者和管理员</option>
            </select></label
          ><label
            >所属服务<input
              v-model="uploadService"
              required
              maxlength="120"
              pattern="[a-zA-Z0-9._-]+"
              placeholder="order-service"
              :readonly="!!updating" /></label
          ><label
            >所属环境<select v-model="uploadEnvironment" :disabled="!!updating">
              <option v-for="env in ['dev', 'test', 'staging', 'prod']" :key="env" :value="env">
                {{ env }}
              </option>
            </select></label
          ><label
            >组件<input
              v-model="uploadComponent"
              maxlength="120"
              :readonly="!!updating"
              placeholder="mysql" /></label
          ><label
            >适用版本<input
              v-model="versionRange"
              maxlength="100"
              :readonly="!!updating"
              placeholder="例如 8.x（可选）" /></label
          ><label class="kb-wide"
            >标签<input
              v-model="tags"
              maxlength="400"
              :readonly="!!updating"
              placeholder="用逗号分隔，例如 数据库,连接池" /></label
          ><label class="kb-wide kb-file"
            >Markdown 文件<input
              type="file"
              accept=".md,text/markdown"
              required
              @change="chooseFile"
            /><span>{{ filename || '选择一份操作手册或故障记录' }}</span></label
          >
        </div>
        <p v-if="fileError" class="error-message" role="alert">{{ fileError }}</p>
        <p v-if="error" class="error-message" role="alert">{{ error }}</p>
        <p v-if="updating" class="kb-help">
          新版本仅替换正文，服务、权限和其他元数据保持不变。切片完成并审核发布前，当前已发布版本继续生效。
        </p>
        <footer class="kb-upload-actions">
          <button type="button" class="secondary" :disabled="saving" @click="closeUpload">
            取消</button
          ><button class="primary" :disabled="saving || !content || !!fileError">
            {{ saving ? '提交中…' : '提交并切片' }}
          </button>
        </footer>
      </form>
    </dialog>
  </main>
</template>
