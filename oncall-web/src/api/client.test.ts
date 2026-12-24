import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, buildIncidentQuery, createApi } from '@/api/client'

afterEach(() => vi.unstubAllGlobals())
describe('incident API boundary', () => {
  it('omits empty filters and safely encodes service names', () => {
    expect(
      buildIncidentQuery({
        page: 2,
        size: 20,
        status: '',
        environment: 'prod',
        service: 'order & payment',
        severity: '',
        assigneeId: '',
        unassigned: false,
        source: '',
        from: '',
        to: '',
      }),
    ).toBe('page=2&size=20&environment=prod&service=order+%26+payment')
  })
  it('preserves a structured conflict and request id', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response(
          JSON.stringify({
            code: 'INCIDENT_VERSION_CONFLICT',
            message: '事件已更新',
            requestId: 'req-1',
          }),
          { status: 409 },
        ),
      ),
    )
    await expect(createApi('Basic value').request('/incidents')).rejects.toMatchObject({
      status: 409,
      code: 'INCIDENT_VERSION_CONFLICT',
      requestId: 'req-1',
    })
  })
  it('reports non-JSON upstream errors without leaking HTML', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(new Response('<html>private upstream</html>', { status: 502 })),
    )
    await expect(createApi('Basic value').request('/incidents')).rejects.toMatchObject({
      status: 502,
      message: '服务暂时不可用，请稍后重试',
    })
  })
  it('reports expired credentials clearly', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('', { status: 401 })))
    await expect(createApi('Basic value').request('/incidents')).rejects.toBeInstanceOf(ApiError)
  })
  it('unwraps data and passes authorization only in the header', async () => {
    const fetcher = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: 'OK', data: { items: [], total: 0 } }), {
        status: 200,
      }),
    )
    vi.stubGlobal('fetch', fetcher)
    expect(await createApi('Basic value').request('/incidents')).toEqual({ items: [], total: 0 })
    expect(fetcher.mock.calls[0]?.[1].headers.get('Authorization')).toBe('Basic value')
  })
})

describe('request resilience', () => {
  it('does not silently accept a malformed success envelope', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{}', { status: 200 })))
    await expect(createApi('Basic value').request('/incidents')).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
    })
  })
  it('handles network failure with a useful message', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')))
    await expect(createApi('Basic value').request('/incidents')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    })
  })
  it('propagates user cancellation instead of turning it into an error banner', async () => {
    const controller = new AbortController()
    controller.abort()
    const cause = new DOMException('Cancelled', 'AbortError')
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(cause))
    await expect(
      createApi('Basic value').request('/incidents', { signal: controller.signal }),
    ).rejects.toBe(cause)
  })
  it('sends JSON mutations with an explicit content type', async () => {
    const fetcher = vi
      .fn()
      .mockResolvedValue(new Response(JSON.stringify({ data: { status: 'ACKNOWLEDGED' } })))
    vi.stubGlobal('fetch', fetcher)
    await createApi('Basic value').request('/incidents/id/transitions', {
      method: 'POST',
      body: '{}',
    })
    expect(fetcher.mock.calls[0]?.[1].headers.get('Content-Type')).toBe('application/json')
    expect(fetcher.mock.calls[0]?.[1].headers.get('X-OnCall-Client')).toBe('web')
  })
  it('explains forbidden responses and tolerates invalid error envelopes', async () => {
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValue(
          new Response(JSON.stringify({ code: 42, message: null, requestId: 42 }), { status: 403 }),
        ),
    )
    await expect(createApi('Basic value').request('/incidents')).rejects.toMatchObject({
      code: 'HTTP_ERROR',
      message: '当前账户没有该操作权限',
    })
  })
})

describe('error display', () => {
  it('includes request ids for support and handles unknown thrown values', async () => {
    const { errorMessage } = await import('@/api/client')
    expect(errorMessage(new ApiError(409, 'CONFLICT', '请重试', 'req-test'))).toBe(
      '请重试（请求编号：req-test）',
    )
    expect(errorMessage(new Error('网络异常'))).toBe('网络异常')
    expect(errorMessage(null)).toBe('操作失败，请稍后重试')
  })
})

describe('multipart uploads', () => {
  it('lets the browser supply the multipart boundary while retaining authentication', async () => {
    const fetcher = vi
      .fn()
      .mockResolvedValue(new Response(JSON.stringify({ data: { taskId: 'task' } })))
    vi.stubGlobal('fetch', fetcher)
    const body = new FormData()
    body.append('file', new Blob(['document']), 'runbook.txt')
    await createApi('Basic value').request('/knowledge/documents', {
      method: 'POST',
      body,
      headers: { 'Content-Type': 'application/json' },
    })
    const options = fetcher.mock.calls[0]?.[1]
    expect(options.body).toBe(body)
    expect(options.headers.has('Content-Type')).toBe(false)
    expect(options.headers.get('Authorization')).toBe('Basic value')
    expect(options.headers.get('X-OnCall-Client')).toBe('web')
  })
})
