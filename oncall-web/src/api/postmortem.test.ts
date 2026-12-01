import { afterEach, expect, it, vi } from 'vitest'
import {
  createPostmortemLoader,
  postmortemStatusLabel,
  publicationLabel,
  canReviewRevision,
  validPostmortem,
} from '@/api/postmortem'
import type { PostmortemState } from '@/api/postmortem'
afterEach(() => vi.unstubAllGlobals())
it('接受旧版自由文本，并拒绝无效的结构化行动项', () => {
  const base = {
    postmortemId: 'p',
    incidentId: 'i',
    status: 'DRAFT',
    version: 0,
    revision: 1,
    authorId: 'operator',
    history: [],
    content: {
      title: '标题',
      summary: '概述',
      rootCause: '根因',
      rootCauseConfirmed: true,
      impact: '影响',
      actualActions: '已执行',
      recoverySummary: '已恢复',
      limitations: '局限',
      actionItems: '旧记录',
    },
  }
  const action = {
    itemId: 'abc',
    title: '核对告警',
    ownerId: 'operator',
    dueDate: '2027-02-01',
    status: 'OPEN',
  }
  expect(validPostmortem(base)).toBe(true)
  expect(validPostmortem({ ...base, content: { ...base.content, actionRegister: [action] } })).toBe(
    true,
  )
  expect(
    validPostmortem({
      ...base,
      content: { ...base.content, actionRegister: [{ ...action, status: 'UNKNOWN' }] },
    }),
  ).toBe(false)
})
const response = (data: unknown, status = 200) =>
  new Response(JSON.stringify({ code: 'SCOPE_DENIED', data }), { status })
it('审核与索引分开，READY之前不称可检索', () => {
  expect(postmortemStatusLabel('IN_REVIEW')).toBe('待人工审核')
  expect(publicationLabel('PUBLISHED', 'PENDING')).not.toBe('已入库，可检索')
  expect(publicationLabel('APPROVED', 'READY')).not.toBe('已入库，可检索')
  expect(publicationLabel('PUBLISHED', 'READY')).toBe('已入库，可检索')
  expect(publicationLabel('WITHDRAWN', 'READY')).not.toBe('已入库，可检索')
})
it('禁止作者自审，仅待审版本与当前审核权限有效', () => {
  expect(canReviewRevision('IN_REVIEW', 'operator', 'admin', true)).toBe(true)
  expect(canReviewRevision('IN_REVIEW', 'admin', 'admin', true)).toBe(false)
  expect(canReviewRevision('DRAFT', 'operator', 'admin', true)).toBe(false)
  expect(canReviewRevision('IN_REVIEW', 'operator', 'admin', false)).toBe(false)
})
it('刷新复盘只读取，不生成草稿或发布', async () => {
  const fetcher = vi
    .fn()
    .mockImplementation((url: string) =>
      Promise.resolve(
        response(
          url.endsWith('/auth/me')
            ? { username: 'operator' }
            : url.endsWith('/ticket-capabilities')
              ? { canApprove: false }
              : [],
        ),
      ),
    )
  vi.stubGlobal('fetch', fetcher)
  let state: PostmortemState | undefined
  await createPostmortemLoader('Basic fixture', (value) => {
    state = value
  }).load('i')
  expect(state?.error).toBe('')
  expect(fetcher.mock.calls.every((call) => (call[1].method ?? 'GET') === 'GET')).toBe(true)
})
it.each([401, 403, 404])('权限%i清理复盘与上报', async (status) => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation(() => Promise.resolve(response(null, status))),
  )
  let state: PostmortemState | undefined
  const denied = vi.fn()
  await createPostmortemLoader(
    'Basic fixture',
    (value) => {
      state = value
    },
    denied,
  ).load('i')
  expect(state?.items).toEqual([])
  expect(denied).toHaveBeenCalled()
})
it('旧事件迟到响应不能覆盖新事件', async () => {
  const pending: Array<(response: Response) => void> = []
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockImplementationOnce(() => new Promise<Response>((resolve) => pending.push(resolve)))
      .mockImplementation((url: string) =>
        Promise.resolve(
          response(
            url.endsWith('/auth/me')
              ? { username: 'admin' }
              : url.endsWith('/ticket-capabilities')
                ? { canApprove: true }
                : [],
          ),
        ),
      ),
  )
  let state: PostmortemState | undefined
  const loader = createPostmortemLoader('Basic fixture', (value) => {
    state = value
  })
  const old = loader.load('old')
  await loader.load('new')
  pending[0]!(response([]))
  await old
  expect(state?.items).toEqual([])
  expect(state?.username).toBe('admin')
})
it('卸载后不发布迟到正文', async () => {
  const pending: Array<(response: Response) => void> = []
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation(() => new Promise<Response>((resolve) => pending.push(resolve))),
  )
  const listener = vi.fn(),
    loader = createPostmortemLoader('Basic fixture', listener)
  const task = loader.load('i')
  loader.dispose()
  for (const done of pending) done(response([]))
  await task
  expect(listener).toHaveBeenCalledTimes(1)
})
it('格式异常不冒充已审核知识', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation(() => Promise.resolve(response({ status: 'PUBLISHED' }))),
  )
  let state: PostmortemState | undefined
  await createPostmortemLoader('Basic fixture', (value) => {
    state = value
  }).load('i')
  expect(state?.error).toContain('格式')
  expect(state?.items).toEqual([])
})
