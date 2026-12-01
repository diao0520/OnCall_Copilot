import { ApiError, createApi, errorMessage } from '@/api/client'
export const postmortemActionStatuses = [
  ['OPEN', '待处理'],
  ['IN_PROGRESS', '处理中'],
  ['DONE', '已完成'],
  ['CANCELLED', '已取消'],
] as const
export type PostmortemActionStatus = (typeof postmortemActionStatuses)[number][0]
export interface PostmortemActionItem {
  itemId: string | null
  title: string
  ownerId: string
  dueDate: string
  status: PostmortemActionStatus
}
export interface PostmortemContent {
  title: string
  summary: string
  rootCause: string
  rootCauseConfirmed: boolean
  impact: string
  actualActions: string
  recoverySummary: string
  limitations: string
  actionItems: string
  actionRegister?: PostmortemActionItem[]
}
export interface PostmortemHistory {
  action: string
  actorId: string
  reason: string
  revision: number
  occurredAt: string
}
export interface Postmortem {
  postmortemId: string
  incidentId: string
  status: string
  version: number
  revision: number
  authorId: string
  reviewerId: string | null
  reviewReason: string | null
  content: PostmortemContent
  snapshot: unknown
  contentHash: string
  reviewedHash: string | null
  kbDocumentId: string | null
  kbVersionId: string | null
  indexId: string | null
  indexStatus: string | null
  errorCode: string | null
  createdAt: string
  updatedAt: string
  history: PostmortemHistory[]
}
export interface PostmortemState {
  loading: boolean
  items: Postmortem[]
  username: string
  canReview: boolean
  error: string
}
export function postmortemStatusLabel(status: string): string {
  return (
    (
      {
        DRAFT: '草稿',
        IN_REVIEW: '待人工审核',
        CHANGES_REQUESTED: '需修改',
        APPROVED: '审核通过',
        PUBLISHED: '已发布',
        WITHDRAWN: '已撤回',
      } as Record<string, string>
    )[status] ?? '未知状态'
  )
}
export function indexStatusLabel(status: string | null): string {
  return (
    (
      {
        PENDING: '等待处理',
        CHUNKING: '正在切片',
        INDEXING: '正在建立索引',
        READY: '索引就绪',
        FAILED: '索引失败',
        WAITING_CONFIGURATION: '等待向量服务配置',
        REVOKED: '已撤销索引',
      } as Record<string, string>
    )[status ?? ''] ?? '未创建索引'
  )
}
export function publicationLabel(status: string, index: string | null): string {
  return status === 'PUBLISHED' && index === 'READY'
    ? '已入库，可检索'
    : status === 'WITHDRAWN'
      ? '已撤回，不可检索'
      : status === 'PUBLISHED'
        ? '已发布，尚不可检索'
        : '当前版本尚未发布'
}
export function canReviewRevision(
  status: string,
  author: string,
  username: string,
  permitted: boolean,
): boolean {
  return status === 'IN_REVIEW' && permitted && author !== username
}
export function canGeneratePostmortem(status: string): boolean {
  return ['RESOLVED', 'CLOSED'].includes(status)
}
export function postmortemErrorMessage(value: unknown): string {
  const code = value && typeof value === 'object' && 'code' in value ? String(value.code) : ''
  return (
    (
      {
        SELF_REVIEW_FORBIDDEN: '作者不能审核自己的复盘，请另一位具权人员审核。',
        POSTMORTEM_SELF_REVIEW_FORBIDDEN: '作者不能审核自己的复盘，请另一位具权人员审核。',
        POSTMORTEM_ACTION_ITEM_INVALID: '请核对行动项和截止日期，再重新提交。',
        POSTMORTEM_ACTION_OWNER_INVALID: '负责人必须是能够访问此事件的有效账号。',
        POSTMORTEM_VERSION_CONFLICT: '复盘已发生变化，已刷新，请核对后重新操作。',
        POSTMORTEM_NOT_READY: '事件尚未恢复或关闭，暂不能生成复盘。',
        POSTMORTEM_REVIEW_REQUIRED: '当前版本尚未通过人工审核，不能发布。',
        POSTMORTEM_INDEX_NOT_READY: '索引尚未就绪，内容暂不可用于检索。',
        POSTMORTEM_TRANSITION_DENIED: '当前状态不允许该动作，请刷新查看。',
        POSTMORTEM_MANAGED: '关联知识由复盘审核流程管理，请在复盘页面操作。',
        IDEMPOTENCY_CONFLICT: '重试内容与原请求不同，请核对后提交。',
        TICKET_SCOPE_DENIED: '当前账号没有此服务或环境的访问权限。',
        VECTOR_NOT_CONFIGURED: '向量服务未配置，发布后需等待配置与索引就绪。',
      } as Record<string, string>
    )[code] ?? errorMessage(value)
  )
}
const contentFields = [
  'title',
  'summary',
  'rootCause',
  'impact',
  'actualActions',
  'recoverySummary',
  'limitations',
  'actionItems',
] as const
function record(x: unknown): x is Record<string, unknown> {
  return x !== null && typeof x === 'object' && !Array.isArray(x)
}
function validActionItem(value: unknown): value is PostmortemActionItem {
  return (
    record(value) &&
    typeof value.itemId === 'string' &&
    typeof value.title === 'string' &&
    typeof value.ownerId === 'string' &&
    typeof value.dueDate === 'string' &&
    /^\d{4}-\d{2}-\d{2}$/.test(value.dueDate) &&
    postmortemActionStatuses.some(([status]) => status === value.status)
  )
}
export function validPostmortem(x: unknown): x is Postmortem {
  return (
    record(x) &&
    typeof x.postmortemId === 'string' &&
    typeof x.incidentId === 'string' &&
    typeof x.status === 'string' &&
    Number.isSafeInteger(x.version) &&
    Number.isSafeInteger(x.revision) &&
    typeof x.authorId === 'string' &&
    record(x.content) &&
    contentFields.every((f) => typeof (x.content as Record<string, unknown>)[f] === 'string') &&
    typeof x.content.rootCauseConfirmed === 'boolean' &&
    (x.content.actionRegister === undefined ||
      (Array.isArray(x.content.actionRegister) &&
        x.content.actionRegister.length <= 30 &&
        x.content.actionRegister.every(validActionItem))) &&
    Array.isArray(x.history)
  )
}
const empty = (error = ''): PostmortemState => ({
  loading: false,
  items: [],
  username: '',
  canReview: false,
  error,
})
export function createPostmortemLoader(
  authorization: string,
  listener: (state: PostmortemState) => void,
  onDenied: (cause: ApiError) => void = () => {},
) {
  const api = createApi(authorization)
  let generation = 0,
    controller: AbortController | undefined,
    disposed = false
  return {
    async load(incidentId: string, signal?: AbortSignal) {
      if (disposed) return
      const current = ++generation
      controller?.abort()
      const own = new AbortController()
      controller = own
      const actual = signal ? AbortSignal.any([signal, own.signal]) : own.signal
      listener({ ...empty(), loading: true })
      try {
        const [items, identity, caps] = await Promise.all([
          api.request<unknown>('/incidents/' + encodeURIComponent(incidentId) + '/postmortems', {
            signal: actual,
          }),
          api.request<unknown>('/auth/me', { signal: actual }),
          api.request<unknown>('/ticket-capabilities', { signal: actual }),
        ])
        if (disposed || current !== generation || actual.aborted) return
        if (
          !Array.isArray(items) ||
          items.length > 100 ||
          !items.every(validPostmortem) ||
          !record(identity) ||
          typeof identity.username !== 'string' ||
          !record(caps) ||
          typeof caps.canApprove !== 'boolean'
        )
          throw new ApiError(200, 'INVALID_POSTMORTEM_RESPONSE', '复盘数据格式不正确')
        listener({
          loading: false,
          items,
          username: identity.username,
          canReview: caps.canApprove,
          error: '',
        })
      } catch (cause) {
        if (disposed || current !== generation || actual.aborted) return
        own.abort()
        listener(empty(postmortemErrorMessage(cause)))
        if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) onDenied(cause)
      }
    },
    dispose() {
      disposed = true
      generation++
      controller?.abort()
    },
  }
}
