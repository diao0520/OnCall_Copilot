export const documentTypes = {
  RUNBOOK: '操作手册',
  POSTMORTEM: '事故复盘',
  FAQ: '常见问题',
  ARCHITECTURE: '架构说明',
  CHANGELOG: '变更记录',
  INCIDENT_SOLUTION: '故障方案',
} as const
export const knowledgeStates: Record<string, string> = {
  UPLOADED: '等待处理',
  PARSING: '解析中',
  CHUNKING: '切片中',
  CHUNKED: '切片完成',
  FAILED: '处理失败',
}
export interface KnowledgeVersion {
  versionId: string
  versionNo: number
  status: string
  reviewStatus: string
  chunkCount: number
  contentSha256: string
  createdAt: string
  errorCode?: string | null
}
export interface KnowledgeDocument {
  docId: string
  title: string
  docType: keyof typeof documentTypes
  service: string
  environment: string
  component: string
  tags: string[]
  ownerId: string
  visibility: 'SCOPE' | 'OWNER'
  deprecated: boolean
  version: number
  activeVersionId: string | null
  latestVersionId: string | null
  indexKind: string
  embeddingStatus: string
  versions?: KnowledgeVersion[]
  versionRange?: string
  effectiveFrom?: string | null
  effectiveTo?: string | null
}
export interface KnowledgePage {
  items: KnowledgeDocument[]
  total: number
  page: number
  size: number
}
export interface KnowledgeChunk {
  chunkId: string
  versionId: string
  chunkNo: number
  sectionTitle: string
  startLine: number
  endLine: number
  textContent: string
  textSha256: string
}
export interface KnowledgeHit extends KnowledgeChunk {
  docId: string
  title: string
  versionNo: number
  score: number
  denseRank?: number | null
  keywordRank?: number | null
}
export interface KnowledgeSearch {
  strategy: string
  embeddingStatus: string
  items: KnowledgeHit[]
  requestedStrategy?: RetrievalStrategy
  degraded?: boolean
  degradedReason?: string | null
  retrievalSessionId?: string | null
}
export type RetrievalStrategy = 'KEYWORD' | 'BM25' | 'SPARSE' | 'DENSE' | 'HYBRID'
export interface RetrievalCapabilities {
  vectorEnabled: boolean
  defaultStrategy: RetrievalStrategy
  availableStrategies: RetrievalStrategy[]
  embeddingModel: string | null
  dimension: number | null
  modelRevision: string | null
  collection: string | null
}
export interface VectorIndex {
  indexId: string
  docId: string
  versionId: string
  status: string
  chunkCount?: number
  errorCode?: string | null
  embeddingModel?: string | null
  dimension?: number | null
  modelRevision?: string | null
}
export const retrievalLabels: Record<RetrievalStrategy, string> = {
  BM25: 'BM25 稀疏检索',
  SPARSE: 'Sparse / BM25',
  KEYWORD: '关键词',
  DENSE: '向量语义',
  HYBRID: '混合 RRF',
}
export const vectorStates: Record<string, string> = {
  PENDING: '等待向量化',
  EMBEDDING: '生成向量',
  INDEXING: '写入索引',
  READY: '向量索引就绪',
  FAILED: '向量索引失败',
  DELETING: '正在清理向量索引',
  DELETED: '向量索引已失效',
}
export function normalizeCapabilities(value: unknown): RetrievalCapabilities {
  const disabled: RetrievalCapabilities = {
    vectorEnabled: false,
    defaultStrategy: 'KEYWORD',
    availableStrategies: ['KEYWORD'],
    embeddingModel: null,
    dimension: null,
    modelRevision: null,
    collection: null,
  }
  if (!value || typeof value !== 'object') return disabled
  const data = value as Record<string, unknown>
  const available = Array.isArray(data.availableStrategies)
    ? data.availableStrategies.filter(
        (item): item is RetrievalStrategy =>
          item === 'KEYWORD' ||
          item === 'BM25' ||
          item === 'SPARSE' ||
          (data.vectorEnabled === true && (item === 'DENSE' || item === 'HYBRID')),
      )
    : []
  if (!available.includes('KEYWORD')) available.unshift('KEYWORD')
  return {
    vectorEnabled: data.vectorEnabled === true,
    defaultStrategy: available.includes(data.defaultStrategy as RetrievalStrategy)
      ? (data.defaultStrategy as RetrievalStrategy)
      : 'KEYWORD',
    availableStrategies: available,
    embeddingModel:
      data.vectorEnabled === true && typeof data.embeddingModel === 'string'
        ? data.embeddingModel
        : null,
    dimension:
      data.vectorEnabled === true &&
      typeof data.dimension === 'number' &&
      Number.isInteger(data.dimension) &&
      data.dimension > 0
        ? data.dimension
        : null,
    modelRevision:
      data.vectorEnabled === true && typeof data.modelRevision === 'string'
        ? data.modelRevision
        : null,
    collection:
      data.vectorEnabled === true && typeof data.collection === 'string' ? data.collection : null,
  }
}
export function vectorTaskTerminal(status: string): boolean {
  return ['READY', 'FAILED', 'DELETED'].includes(status)
}
export interface KnowledgeUpload {
  title: string
  docType: keyof typeof documentTypes
  service: string
  environment: string
  component: string
  tags: string[]
  visibility: 'SCOPE' | 'OWNER'
  filename: string
  content: string
  versionRange: string
  effectiveFrom?: string | null
  effectiveTo?: string | null
}
export function documentQuery(filters: {
  page: number
  service: string
  environment: string
  docType: string
  component: string
}): string {
  const query = new URLSearchParams({ page: String(filters.page), size: '20' })
  for (const key of ['service', 'environment', 'docType', 'component'] as const)
    if (filters[key].trim()) query.set(key, filters[key].trim())
  return query.toString()
}

export function validateKnowledgeFile(file: Pick<File, 'name' | 'size'>): string {
  if (
    file.name.length > 160 ||
    !/^[^\\/\p{Cc}]+\.(md|txt|pdf|docx)$/iu.test(file.name) ||
    file.name.includes('..')
  )
    return '请选择文件名合法的 MD、TXT、PDF 或 DOCX 文档'
  if (file.size === 0) return '文档不能为空'
  if (file.size > 10 * 1024 * 1024) return '文件不能超过 10 MiB'
  return ''
}
export function knowledgeUploadForm(
  file: File,
  metadata: KnowledgeUpload & { expectedVersion?: number },
): FormData {
  const form = new FormData()
  form.append('file', file)
  form.append('metadata', new Blob([JSON.stringify(metadata)], { type: 'application/json' }))
  return form
}
