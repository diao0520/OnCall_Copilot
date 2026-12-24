<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, createApi, errorMessage } from '@/api/client'
import KnowledgeDocumentDrawer from '@/components/knowledge/KnowledgeDocumentDrawer.vue'
import KnowledgeEvaluationPanel from '@/components/knowledge/KnowledgeEvaluationPanel.vue'
import {
  documentTypes,
  documentQuery,
  validateKnowledgeFile,
  knowledgeUploadForm,
  normalizeCapabilities,
  retrievalLabels,
} from '@/api/knowledge'
import type {
  KnowledgeDocument,
  KnowledgePage,
  KnowledgeSearch,
  KnowledgeUpload,
  RetrievalStrategy,
} from '@/api/knowledge'
import '@/assets/styles/knowledge.css'
import { usePermissionStore } from '@/stores/permission'
const props = defineProps<{ authorization: string; username: string; documentId?: string }>()
const emit = defineEmits<{ unauthorized: []; selectDocument: [id?: string] }>()
/**
 * 知识库写权限改由 RBAC 按钮权限 `knowledge:write` 决定，
 * 不再用账号名硬编码；管理员在 V61 里被授予该权限，语义与后端一致。
 */
const permission = usePermissionStore()
const canManage = computed(() => permission.can('knowledge:write'))
const canEvaluate = computed(() => permission.can('knowledge:evaluate'))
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
const selected = computed(() => props.documentId)
const showUpload = ref(false),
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
const selectedFile = ref<File>()
const filename = ref(''),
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
const environments = ['dev', 'test', 'staging', 'prod']
const typeOptions = computed(() =>
  Object.entries(documentTypes).map(([value, label]) => ({ value, label })),
)
const strategyOptions = computed(() =>
  Object.entries(retrievalLabels).map(([value, label]) => ({
    value,
    label,
    disabled: !capabilities.value.availableStrategies.includes(value as RetrievalStrategy),
  })),
)
function typeLabel(value: string): string {
  return documentTypes[value as keyof typeof documentTypes] ?? value
}
const visibilityOptions = [
  { value: 'SCOPE', label: '按服务 / 环境授权' },
  { value: 'OWNER', label: '仅所有者和管理员' },
]
const sparse = computed(() => ['KEYWORD', 'BM25', 'SPARSE'].includes(strategy.value))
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
  selectedFile.value = undefined
  filename.value = ''
  fileError.value = ''
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file) return
  fileError.value = validateKnowledgeFile(file)
  if (fileError.value) return
  selectedFile.value = file
  filename.value = file.name
  if (!title.value) title.value = file.name.replace(/\.(md|txt|pdf|docx)$/i, '')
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
  selectedFile.value = undefined
  filename.value = ''
  fileError.value = ''
  error.value = ''
  success.value = ''
  emit('selectDocument')
  showUpload.value = true
  await nextTick()
  uploadDialog.value?.showModal()
}
function closeUpload(): void {
  if (!saving.value) showUpload.value = false
}
async function upload(): Promise<void> {
  const file = selectedFile.value
  fileError.value = file ? validateKnowledgeFile(file) : '请选择文档'
  if (!file || fileError.value || saving.value) return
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
    content: '',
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
      body: knowledgeUploadForm(file, body),
      signal: controller.signal,
    })
    showUpload.value = false
    selectedFile.value = undefined
    success.value = '文档已接收，正在处理。切片完成后需人工审核发布。'
    await load(1)
    emit('selectDocument', result.docId)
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
        <h1>知识库</h1>
      </div>
      <div class="kb-heading-actions">
        <el-button :disabled="loading" @click="load()">刷新文档</el-button>
        <el-button v-if="canManage" type="primary" @click="openUpload()">＋ 上传知识文档</el-button>
      </div>
    </section>
    <div class="kb-feature-note">
      <span class="kb-note-icon">▤</span>
      <div>
        <p>
          {{
            capabilities.vectorEnabled
              ? '向量连接已配置；文档切片、审核发布与向量索引为独立步骤。'
              : '支持 MD / TXT / PDF / DOCX 入库与关键词、BM25 检索；切片完成后需审核发布。'
          }}
        </p>
      </div>
      <el-tag type="info" effect="plain">{{
        capabilities.vectorEnabled ? 'VECTOR AVAILABLE' : 'SPARSE / BM25'
      }}</el-tag>
    </div>
    <el-alert
      v-if="success"
      role="status"
      type="success"
      :title="success"
      :closable="false"
      show-icon
    />
    <section class="incident-panel kb-library" :aria-busy="loading">
      <div class="panel-heading">
        <div>
          <h2>
            文档资料 <span>{{ total }}</span>
          </h2>
          <p>按服务、环境和组件管理可核验的运维知识</p>
        </div>
        <el-tag type="info" effect="plain">{{ canManage ? '知识管理员' : '授权只读' }}</el-tag>
      </div>
      <el-form class="filters kb-filters" label-position="top" @submit.prevent="load(1)">
        <el-form-item label="服务">
          <el-input v-model="service" maxlength="120" placeholder="全部授权服务" />
        </el-form-item>
        <el-form-item label="环境">
          <el-select v-model="environment" placeholder="全部环境">
            <el-option label="全部环境" value="" />
            <el-option v-for="env in environments" :key="env" :label="env" :value="env" />
          </el-select>
        </el-form-item>
        <el-form-item label="资料类型">
          <el-select v-model="docType" placeholder="全部类型">
            <el-option label="全部类型" value="" />
            <el-option
              v-for="option in typeOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="组件">
          <el-input v-model="component" maxlength="120" placeholder="例如 MySQL" />
        </el-form-item>
        <el-form-item>
          <el-button native-type="submit" :disabled="loading">筛选文档</el-button>
        </el-form-item>
      </el-form>
      <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
      <div v-if="loading && !documents.length" class="state-block">
        <el-skeleton :rows="3" animated />
      </div>
      <el-empty
        v-else-if="!documents.length && !error"
        :description="
          canManage ? '上传第一份操作手册，建立可追溯的排查依据。' : '当前授权范围内还没有文档。'
        "
      >
        <template #description>
          <h3>暂无符合条件的文档</h3>
          <p>
            {{
              canManage
                ? '上传第一份操作手册，建立可追溯的排查依据。'
                : '当前授权范围内还没有文档。'
            }}
          </p>
        </template>
      </el-empty>
      <el-table v-else-if="documents.length" :data="documents" row-key="docId" stripe>
        <el-table-column label="文档 / 类型" min-width="220">
          <template #default="{ row }">
            <el-button
              text
              type="primary"
              class="incident-link"
              @click="emit('selectDocument', row.docId)"
            >
              {{ row.title }}
            </el-button>
            <span class="cell-subline">{{ typeLabel(row.docType) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="服务 / 环境" min-width="160">
          <template #default="{ row }">
            {{ row.service }}<span class="cell-subline">{{ row.environment }}</span>
          </template>
        </el-table-column>
        <el-table-column label="组件" min-width="120">
          <template #default="{ row }">{{ row.component || '—' }}</template>
        </el-table-column>
        <el-table-column label="发布状态" min-width="160">
          <template #default="{ row }">
            <el-tag :type="row.activeVersionId ? 'success' : 'info'" effect="light" size="small">
              {{ row.activeVersionId ? '已发布版本可检索' : '待处理或审核' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="ownerId" label="所有者" min-width="120" />
        <el-table-column label="操作" min-width="110">
          <template #default="{ row }">
            <el-button
              text
              type="primary"
              :aria-label="'查看文档：' + row.title"
              @click="emit('selectDocument', row.docId)"
            >
              查看 ↗
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <footer class="table-footer">
        <span>共 {{ total }} 份文档 · 每页 20 条</span>
        <el-pagination
          layout="prev, pager, next"
          :total="total"
          :page-size="20"
          :current-page="page"
          :disabled="loading"
          @current-change="load"
        />
      </footer>
    </section>
    <section class="incident-panel kb-search">
      <div class="panel-heading">
        <div>
          <h2>知识检索预览</h2>
          <p>仅检索当前已发布、有效且有权限的文档切片</p>
        </div>
        <el-tag type="info" effect="plain">{{ sparse ? '无模型调用' : '使用 Embedding' }}</el-tag>
      </div>
      <div class="kb-retrieval-controls">
        <el-form label-position="top" @submit.prevent>
          <el-form-item label="检索策略">
            <el-select v-model="strategy" aria-label="检索策略">
              <el-option
                v-for="option in strategyOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
                :disabled="option.disabled"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-checkbox v-model="allowFallback" :disabled="sparse">
              向量服务不可用时允许退回关键词
            </el-checkbox>
          </el-form-item>
        </el-form>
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
      <el-form class="kb-search-form" label-position="top" @submit.prevent="search">
        <el-form-item label="检索关键词" class="kb-question">
          <el-input
            v-model="query"
            maxlength="500"
            placeholder="例如 HikariPool、连接池耗尽、HTTP 502"
          />
        </el-form-item>
        <el-form-item label="检索服务">
          <el-input v-model="searchService" maxlength="120" placeholder="order-service" />
        </el-form-item>
        <el-form-item label="检索环境">
          <el-select v-model="searchEnvironment">
            <el-option v-for="env in environments" :key="env" :label="env" :value="env" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" native-type="submit" :disabled="searching">
            {{ searching ? '检索中…' : '检索知识' }}
          </el-button>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="searchError"
        class="kb-search-feedback"
        type="error"
        :title="searchError"
        :closable="false"
        show-icon
      />
      <el-alert
        v-if="searchResults?.degraded"
        class="kb-degraded"
        type="warning"
        :closable="false"
        show-icon
      >
        <template #title>
          {{
            searchResults.strategy === 'KEYWORD_V1'
              ? '本次已降级为关键词检索'
              : searchResults.strategy === 'BM25_V1'
                ? '本次已降级为 BM25 稀疏检索'
                : '本次向量索引覆盖不完整'
          }}：{{
            searchResults.degradedReason === 'PARTIAL_VECTOR_INDEX'
              ? '部分有效切片尚未建立当前模型的向量索引'
              : '向量路径暂不可用，可检查服务与索引状态'
          }}
        </template>
      </el-alert>
      <p v-if="searchResults" class="kb-help kb-search-feedback">
        实际策略：{{ searchResults.strategy
        }}<span v-if="searchResults.retrievalSessionId">
          · 检索记录：{{ searchResults.retrievalSessionId }}</span
        >
      </p>
      <el-empty
        v-if="hasSearched && !searching && !searchError && !searchResults?.items.length"
        class="kb-search-empty"
        description="没有找到当前范围内的匹配证据。可调整关键词，或检查文档是否已审核发布。"
        :image-size="64"
      />
      <div v-if="searchResults?.items.length" class="kb-results">
        <el-card
          v-for="hit in searchResults.items"
          :key="hit.chunkId"
          class="kb-hit"
          shadow="never"
        >
          <div class="kb-section-title">
            <el-button
              text
              type="primary"
              class="incident-link"
              @click="emit('selectDocument', hit.docId)"
            >
              {{ hit.title }}
            </el-button>
            <el-tag type="info" effect="plain">V{{ hit.versionNo }}</el-tag>
          </div>
          <p>{{ hit.sectionTitle || '正文' }} · 第 {{ hit.startLine }}—{{ hit.endLine }} 行</p>
          <pre>{{ hit.textContent }}</pre>
          <p class="kb-id">引用：{{ hit.versionId }} / {{ hit.chunkId }}</p>
          <p class="kb-rank">
            得分 {{ hit.score }}<span v-if="hit.denseRank"> · 向量排名 {{ hit.denseRank }}</span
            ><span v-if="hit.keywordRank"> · 关键词排名 {{ hit.keywordRank }}</span>
          </p>
        </el-card>
        <p class="kb-help">排名是检索相关性排序，不是根因概率或 AI 置信度。</p>
      </div>
    </section>
    <KnowledgeEvaluationPanel
      v-if="canEvaluate"
      :authorization="authorization"
      @unauthorized="emit('unauthorized')"
    />
    <KnowledgeDocumentDrawer
      v-if="selected"
      :key="selected"
      :doc-id="selected"
      :authorization="authorization"
      :can-manage="canManage"
      :capabilities="capabilities"
      @close="emit('selectDocument')"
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
      <el-form label-position="top" @submit.prevent="upload">
        <header class="kb-section-title">
          <div>
            <h2 id="upload-title">{{ updating ? '上传文档新版本' : '上传知识文档' }}</h2>
          </div>
          <el-button
            class="close-button"
            aria-label="关闭上传"
            :disabled="saving"
            text
            @click="closeUpload"
          >
            ×
          </el-button>
        </header>
        <p class="kb-help">
          支持 MD、TXT（UTF-8）、PDF、DOCX，文件最多 10 MiB；解析后最多 512 KiB / 200000 字符。扫描
          PDF 需先 OCR，内容按纯文本处理。
        </p>
        <div class="kb-upload-grid">
          <el-form-item label="文档标题" class="kb-wide">
            <el-input v-model="title" maxlength="300" :readonly="!!updating" />
          </el-form-item>
          <el-form-item label="文档类型">
            <el-select v-model="type" :disabled="!!updating">
              <el-option
                v-for="option in typeOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="可见范围">
            <el-select v-model="visibility" :disabled="!!updating">
              <el-option
                v-for="option in visibilityOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="所属服务">
            <el-input
              v-model="uploadService"
              maxlength="120"
              pattern="[a-zA-Z0-9._-]+"
              placeholder="order-service"
              :readonly="!!updating"
            />
          </el-form-item>
          <el-form-item label="所属环境">
            <el-select v-model="uploadEnvironment" :disabled="!!updating">
              <el-option v-for="env in environments" :key="env" :label="env" :value="env" />
            </el-select>
          </el-form-item>
          <el-form-item label="组件">
            <el-input
              v-model="uploadComponent"
              maxlength="120"
              :readonly="!!updating"
              placeholder="mysql"
            />
          </el-form-item>
          <el-form-item label="适用版本">
            <el-input
              v-model="versionRange"
              maxlength="100"
              :readonly="!!updating"
              placeholder="例如 8.x（可选）"
            />
          </el-form-item>
          <el-form-item label="标签" class="kb-wide">
            <el-input
              v-model="tags"
              maxlength="400"
              :readonly="!!updating"
              placeholder="用逗号分隔，例如 数据库,连接池"
            />
          </el-form-item>
          <label class="kb-wide kb-file">
            知识文档文件
            <input
              type="file"
              accept=".md,.txt,.pdf,.docx,text/markdown,text/plain,application/pdf,application/vnd.openxmlformats-officedocument.wordprocessingml.document"
              required
              @change="chooseFile"
            />
            <span>{{ filename || '选择一份操作手册或故障记录' }}</span>
          </label>
        </div>
        <el-alert v-if="fileError" type="error" :title="fileError" :closable="false" show-icon />
        <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
        <p v-if="updating" class="kb-help">
          新版本仅替换正文，服务、权限和其他元数据保持不变。切片完成并审核发布前，当前已发布版本继续生效。
        </p>
        <footer class="kb-upload-actions">
          <el-button :disabled="saving" @click="closeUpload">取消</el-button>
          <el-button
            type="primary"
            native-type="submit"
            :disabled="saving || !selectedFile || !!fileError"
          >
            {{ saving ? '提交中…' : '提交并切片' }}
          </el-button>
        </footer>
      </el-form>
    </dialog>
  </main>
</template>

<style scoped>
.state-block {
  padding: 16px 0;
}
.kb-upload-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 0 16px;
}
.kb-wide {
  grid-column: 1 / -1;
}
.kb-file {
  display: grid;
  gap: 7px;
  font-size: 12px;
  color: var(--ui-text);
  margin-bottom: 12px;
}
.kb-file input {
  box-sizing: border-box;
  width: 100%;
  max-width: 100%;
}
.cell-subline {
  display: block;
  font-size: 12px;
  color: var(--ui-muted);
}
.kb-heading-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
