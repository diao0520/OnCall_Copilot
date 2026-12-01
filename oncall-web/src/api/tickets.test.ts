import { afterEach, expect, it, vi } from 'vitest'
import {
  createTicketLoader,
  createTicketCommand,
  ticketStatusLabel,
  ticketErrorMessage,
} from '@/api/tickets'
import type { TicketState } from '@/api/tickets'
afterEach(() => vi.unstubAllGlobals())
const response = (data: unknown, status = 200) =>
  new Response(JSON.stringify({ code: 'SCOPE_DENIED', data }), { status })
const capabilities = {
  username: 'operator',
  canRequest: true,
  canApprove: false,
  canExecute: true,
  canAssign: false,
  assignees: ['operator'],
  allowSelfApproval: false,
  services: ['order-service'],
  environments: ['dev'],
}
it('工单状态和错误提示明确批准不等于创建', () => {
  expect(ticketStatusLabel('APPROVED')).toBe('已批准')
  expect(ticketStatusLabel('WAITING_VERIFY')).toBe('等待恢复验证')
  expect(ticketErrorMessage({ code: 'SELF_APPROVAL_FORBIDDEN' })).toContain('本人')
})
it('写命令网络重试使用相同幂等键和内容', async () => {
  const fetcher = vi
    .fn()
    .mockRejectedValueOnce(Error('offline'))
    .mockResolvedValueOnce(response({ approvalId: 'a' }))
  vi.stubGlobal('fetch', fetcher)
  const command = createTicketCommand('Basic fixture', '/approvals', {
    incidentId: 'inc',
    title: 'draft',
  })
  await expect(command.send()).rejects.toThrow()
  await command.send()
  const a = fetcher.mock.calls[0]![1],
    b = fetcher.mock.calls[1]![1]
  expect(a.headers.get('Idempotency-Key')).toBe(b.headers.get('Idempotency-Key'))
  expect(a.body).toBe(b.body)
  expect(a.headers.get('X-OnCall-Client')).toBe('web')
})
it('列表只读请求编码事件范围并保留授权头', async () => {
  const fetcher = vi
    .fn()
    .mockImplementation((url: string) =>
      Promise.resolve(
        response(
          url.includes('ticket-capabilities')
            ? capabilities
            : url.includes('/auth/me')
              ? { username: 'operator' }
              : [],
        ),
      ),
    )
  vi.stubGlobal('fetch', fetcher)
  const states: TicketState[] = []
  await createTicketLoader('Basic fixture', (s) => states.push(s)).load('inc/a')
  expect(fetcher.mock.calls.some((call) => String(call[0]).includes('inc%2Fa'))).toBe(true)
  expect(
    fetcher.mock.calls.every((call) => call[1].headers.get('Authorization') === 'Basic fixture'),
  ).toBe(true)
  expect(states.at(-1)?.username).toBe('operator')
})
it.each([401, 403, 404])('权限%i时清除敏感记录并上报', async (status) => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(response(null, status)))
  const states: TicketState[] = [],
    denied = vi.fn()
  await createTicketLoader('Basic fixture', (s) => states.push(s), denied).load('inc')
  expect(states.at(-1)?.approvals).toEqual([])
  expect(states.at(-1)?.orders).toEqual([])
  expect(states.at(-1)?.capabilities).toBeNull()
  expect(denied).toHaveBeenCalled()
})
it('切换事件后迟到响应不写回新事件', async () => {
  const pending: ((r: Response) => void)[] = []
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockImplementation((url: string) =>
        String(url).includes('old')
          ? new Promise<Response>((resolve) => pending.push(resolve))
          : Promise.resolve(
              response(
                String(url).includes('ticket-capabilities')
                  ? capabilities
                  : String(url).includes('/auth/me')
                    ? { username: 'operator' }
                    : [],
              ),
            ),
      ),
  )
  const states: TicketState[] = []
  const loader = createTicketLoader('Basic fixture', (s) => states.push(s))
  const old = loader.load('old')
  await loader.load('new')
  for (const resolve of pending) resolve(response([{ approvalId: 'private-old' }]))
  await old
  expect(states.at(-1)?.approvals).toEqual([])
})
it('卸载后迟到响应不能重新出现', async () => {
  let resolve: ((r: Response) => void) | undefined
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation(
      () =>
        new Promise<Response>((r) => {
          resolve = r
        }),
    ),
  )
  const listener = vi.fn(),
    loader = createTicketLoader('Basic fixture', listener)
  void loader.load('old')
  loader.dispose()
  resolve?.(response([]))
  await Promise.resolve()
  const count = listener.mock.calls.length
  await loader.load('new')
  expect(listener.mock.calls.length).toBe(count)
})

it('损坏数据不作为空列表或已授权内容展示', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(response({ private: 'bad-response' })))
  const states: TicketState[] = []
  await createTicketLoader('Basic fixture', (state) => states.push(state)).load('inc')
  expect(states.at(-1)?.capabilities).toBeNull()
  expect(states.at(-1)?.error).toContain('格式')
})
it('不同写命令不能共享幂等键，内容在创建命令时冻结', async () => {
  const fetcher = vi.fn().mockImplementation(() => Promise.resolve(response({})))
  vi.stubGlobal('fetch', fetcher)
  const body = { reason: '原始说明' }
  const first = createTicketCommand('Basic fixture', '/approvals/a/decisions', body)
  body.reason = '变更说明'
  await first.send()
  await createTicketCommand('Basic fixture', '/approvals/a/decisions', body).send()
  expect(fetcher.mock.calls[0]![1].headers.get('Idempotency-Key')).not.toBe(
    fetcher.mock.calls[1]![1].headers.get('Idempotency-Key'),
  )
  expect(fetcher.mock.calls[0]![1].body).toContain('原始说明')
})
it('外部取消后响应不再写回', async () => {
  const states: TicketState[] = [],
    control = new AbortController()
  let resolve: ((r: Response) => void) | undefined
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation(
      () =>
        new Promise<Response>((r) => {
          resolve = r
        }),
    ),
  )
  const loader = createTicketLoader('Basic fixture', (state) => states.push(state))
  void loader.load('inc', control.signal)
  control.abort()
  resolve?.(response([]))
  await Promise.resolve()
  expect(states.at(-1)?.capabilities).toBeNull()
})
it.each(['APPROVAL_VERSION_CONFLICT', 'WORK_ORDER_VERSION_CONFLICT', 'EVIDENCE_REVOKED'])(
  '业务错误%s显示明确下一步',
  (code) => {
    expect(ticketErrorMessage({ code })).not.toContain('操作失败')
  },
)
