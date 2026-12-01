import { afterEach, expect, it, vi } from 'vitest'
import { loginSession } from '@/api/auth'
afterEach(() => vi.unstubAllGlobals())
it('登录凭据仅发送到登录端点并换取会话令牌', async () => {
  const fetcher = vi
    .fn()
    .mockResolvedValue(
      new Response(
        JSON.stringify({
          data: { accessToken: 'session-token', expiresAt: '2026-11-16T23:00:00Z' },
        }),
      ),
    )
  vi.stubGlobal('fetch', fetcher)
  expect(await loginSession(' operator ', 'secret-password')).toBe('Bearer session-token')
  expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/auth/login')
  expect(JSON.parse(fetcher.mock.calls[0]?.[1].body)).toEqual({
    username: 'operator',
    password: 'secret-password',
  })
})
it('登录响应缺少合法令牌时拒绝进入工作台', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(new Response(JSON.stringify({ data: { accessToken: '' } }))),
  )
  await expect(loginSession('operator', 'secret-password')).rejects.toMatchObject({
    code: 'INVALID_RESPONSE',
  })
})
