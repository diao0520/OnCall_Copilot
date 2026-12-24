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

export type EvaluationStrategy = 'KEYWORD' | 'BM25' | 'DENSE' | 'HYBRID'
export const evaluationStrategies: { value: EvaluationStrategy; label: string }[] = [
  { value: 'KEYWORD', label: '关键词（SQL 包含计数）' },
  { value: 'BM25', label: 'BM25 稀疏检索' },
  { value: 'DENSE', label: '向量语义（需启用 Embedding）' },
  { value: 'HYBRID', label: '混合 RRF（需启用 Embedding）' },
]
export const evaluationStates: Record<string, string> = {
  QUEUED: '排队中',
  RUNNING: '执行中',
  COMPLETED: '已完成',
  FAILED: '失败',
}
export const evaluationFailureCodes: Record<string, string> = {
  NO_CANDIDATES: '没有任何候选',
  EXPECTED_DOC_NOT_RETRIEVED: '未检索到预期文档',
  EXPECTED_DOC_BELOW_TOPK: '预期文档排在 TopK 之外',
  UNANSWERABLE_RETRIEVED: '无答案题仍返回了文档',
}
export const evaluationRunErrors: Record<string, string> = {
  VECTOR_NOT_CONFIGURED: '向量检索未启用，DENSE/HYBRID 评测需先配置 Embedding 服务',
  EVALUATION_FAILED: '评测执行失败，请查看服务端日志后重试',
  DATASET_VERSION_NOT_FOUND: '评测数据集版本不存在',
}
export interface EvaluationAccepted {
  runId: string
  status: string
}
export interface EvaluationTargetCheck {
  metric: string
  comparator: string
  target: number
  actual: number
  passed: boolean
}
export interface EvaluationMetrics {
  totalCases: number
  answerableCases: number
  unanswerableCases: number
  passedCases: number
  failedCases: number
  recallAt5?: number | null
  recallAt10?: number | null
  mrrAt10?: number | null
  ndcgAt10?: number | null
  recallAtK?: number | null
  mrrAtK?: number | null
  ndcgAtK?: number | null
  p95LatencyMs: number
  noAnswerEmptyRate?: number | null
  unanswerableNonEmptyRate?: number | null
  generationQuality: string
  metricScope: string
  targets: EvaluationTargetCheck[]
}
export interface EvaluationCandidate {
  rank: number
  docId: string
  chunkId: string
  title: string
  sectionTitle: string
  startLine: number
  endLine: number
  score: number
  keywordRank?: number | null
  denseRank?: number | null
}
export interface EvaluationCase {
  caseId: string
  query: string
  answerable: boolean
  expectedDocIds: string[]
  actualDocIds: string[]
  candidates: EvaluationCandidate[]
  firstRelevantRank?: number | null
  recallAtK: number
  reciprocalRank: number
  ndcgAtK: number
  latencyMs: number
  failureCode?: string | null
  passed: boolean
}
export interface EvaluationRunView {
  runId: string
  datasetVersion: string
  strategy: string
  topK: number
  rrfK: number
  status: string
  requestedBy: string
  gitCommit?: string | null
  embeddingModel?: string | null
  embeddingDimension?: number | null
  indexType?: string | null
  hardware?: string | null
  startedAt?: string | null
  completedAt?: string | null
  durationMs?: number | null
  errorCode?: string | null
  metrics?: EvaluationMetrics | null
  cases: EvaluationCase[]
}
export interface EvaluationFormInput {
  strategy: EvaluationStrategy
  topK: number
  rrfK: number
  datasetVersion: string
}
/** 校验与后端 `RunRequest` 相同的边界；返回空串代表通过。 */
export function validateEvaluationForm(input: EvaluationFormInput): string {
  if (!evaluationStrategies.some((item) => item.value === input.strategy))
    return '请选择支持的评测策略'
  if (!Number.isInteger(input.topK) || input.topK < 1 || input.topK > 20)
    return 'TopK 需为 1–20 的整数'
  if (!Number.isInteger(input.rrfK) || input.rrfK < 1 || input.rrfK > 1000)
    return 'RRF k 需为 1–1000 的整数'
  const version = input.datasetVersion.trim()
  if (!version) return '请填写评测数据集版本'
  if (version.length > 64) return '评测数据集版本不能超过 64 个字符'
  return ''
}
export function evaluationPayload(input: EvaluationFormInput): {
  datasetVersion: string
  strategy: EvaluationStrategy
  topK: number
  rrfK: number
} {
  return {
    datasetVersion: input.datasetVersion.trim(),
    strategy: input.strategy,
    topK: input.topK,
    rrfK: input.rrfK,
  }
}
export function evaluationTerminal(status: string): boolean {
  return status === 'COMPLETED' || status === 'FAILED'
}
export function evaluationExportPath(runId: string, format: 'markdown' | 'csv'): string {
  return '/knowledge/evaluations/' + encodeURIComponent(runId) + '?format=' + format
}
export function evaluationFailureLabel(code?: string | null): string {
  if (!code) return '无'
  return evaluationFailureCodes[code] ?? code
}
export function evaluationRunErrorLabel(code?: string | null): string {
  if (!code) return ''
  return evaluationRunErrors[code] ?? '评测失败（' + code + '）'
}
export function formatMetric(value?: number | null, digits = 3): string {
  return typeof value === 'number' && Number.isFinite(value) ? value.toFixed(digits) : '—'
}
export function formatRate(value?: number | null, digits = 1): string {
  return typeof value === 'number' && Number.isFinite(value)
    ? (value * 100).toFixed(digits) + '%'
    : '—'
}
