import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/client'
import {
  createToolEvidenceLoader,
  toolOriginLabel,
  toolStatusLabel,
  toolStatusTone,
  toolObservationLabel,
  toolNameLabel,
} from '@/api/tools'
afterEach(() => vi.unstubAllGlobals())
const envelope = (data: unknown, status = 200) =>
  new Response(JSON.stringify({ code: status === 200 ? 'OK' : 'FORBIDDEN', data }), { status })
const call = { toolCallId: 'call-a', tool: 'METRICS', status: 'SUCCESS', current: true }

describe('工具证据状态语义', () => {
  it('未配置、超时和未知状态不能显示为成功，来源显著区分真实与配置或模拟', () => {
    expect(toolStatusTone('SUCCESS')).toBe('success')
    for (const status of ['NOT_CONFIGURED', 'TIMEOUT', 'FAILED', 'QUEUED', 'mystery'])
      expect(toolStatusTone(status)).not.toBe('success')
    expect(toolStatusLabel('NOT_CONFIGURED')).toBe('未配置')
    expect(toolStatusLabel('TIMEOUT')).toBe('请求超时')
    expect(toolOriginLabel('REAL_LOCAL')).toBe('真实本地数据')
    expect(toolOriginLabel('REAL_REMOTE')).toBe('真实远程数据')
    expect(toolOriginLabel('CONFIGURATION')).toBe('配置证据')
    expect(toolOriginLabel('MOCK')).toBe('模拟数据')
    expect(toolObservationLabel('jvm_heap_used_bytes')).toContain('堆内存')
  })
})

describe('工具证据授权读取与迟到结果隔离', () => {
  it('未知工具与观测名称保留原名，未知来源和状态明确待确认', () => {
    expect(toolStatusLabel('unknown')).toBe('未知状态')
    expect(toolOriginLabel('unknown')).toBe('来源待确认')
    expect(toolOriginLabel(null)).toBe('尚无数据来源')
    expect(toolNameLabel('health_check')).toBe('读取服务健康')
    expect(toolNameLabel('unmapped_tool')).toBe('unmapped_tool')
    expect(toolObservationLabel('unmapped_observation')).toBe('unmapped_observation')
    expect(toolStatusTone('RUNNING')).toBe('running')
    expect(toolStatusTone('PARTIAL')).toBe('warning')
    expect(toolStatusTone('DENIED')).toBe('danger')
    expect(toolStatusTone('CANCELLED')).toBe('neutral')
  })
  it('异常列表形状安全失败，外部中止和已卸载读取不会提交状态', async () => {
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce(envelope({ items: [] }))
      .mockResolvedValueOnce(envelope([]))
    vi.stubGlobal('fetch', fetcher)
    const states: { calls: unknown[]; error: string }[] = []
    const loader = createToolEvidenceLoader('Basic secret', (state) => states.push(state))
    await loader.load('session-a', new AbortController().signal)
    expect(states.at(-1)?.calls).toEqual([])
    expect(states.at(-1)?.error).toBe('工具证据格式不正确')
    loader.dispose()
    await loader.load('session-a')
    expect(fetcher).toHaveBeenCalledTimes(2)
  })
  it('只用认证 GET 读取固定会话端点，传递中止信号，不向URL写入凭据', async () => {
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce(envelope([call]))
      .mockResolvedValueOnce(envelope([]))
    vi.stubGlobal('fetch', fetcher)
    const states: { loading: boolean; calls: unknown[] }[] = []
    const loader = createToolEvidenceLoader('Basic secret', (state) => states.push(state))
    await loader.load('session-a')
    expect(states.at(-1)?.calls).toHaveLength(1)
    expect(fetcher.mock.calls.map((args) => args[0])).toEqual([
      '/api/v1/diagnoses/session-a/tool-calls',
      '/api/v1/diagnoses/session-a/evidence',
    ])
    for (const [, options] of fetcher.mock.calls) {
      expect(options.method).toBeUndefined()
      expect(options.headers.get('Authorization')).toBe('Basic secret')
      expect(options.signal).toBeInstanceOf(AbortSignal)
    }
  })
  it.each([401, 403, 404])('任一端点返回 %i 时立即清空工具缓存并通知父面板', async (status) => {
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce(envelope([call]))
      .mockResolvedValueOnce(envelope([]))
      .mockResolvedValueOnce(envelope(null, status))
      .mockResolvedValueOnce(envelope([]))
    vi.stubGlobal('fetch', fetcher)
    const states: { calls: unknown[]; evidence: unknown[]; loading: boolean }[] = []
    const denied = vi.fn()
    const loader = createToolEvidenceLoader('Basic secret', (state) => states.push(state), denied)
    await loader.load('session-a')
    expect(states.at(-1)?.calls).toHaveLength(1)
    await loader.load('session-a')
    expect(states.at(-1)?.calls).toEqual([])
    expect(states.at(-1)?.evidence).toEqual([])
    expect(denied).toHaveBeenCalledWith(expect.any(ApiError))
    expect(denied.mock.calls[0]?.[0].status).toBe(status)
  })
  it('切换会话后旧的迟到响应不覆盖当前会话，也不传播旧403', async () => {
    let oldResolve: ((response: Response) => void) | undefined
    const old = new Promise<Response>((resolve) => {
      oldResolve = resolve
    })
    const fetcher = vi
      .fn()
      .mockReturnValueOnce(old)
      .mockResolvedValueOnce(envelope([]))
      .mockResolvedValueOnce(envelope([{ ...call, toolCallId: 'call-b' }]))
      .mockResolvedValueOnce(envelope([]))
    vi.stubGlobal('fetch', fetcher)
    const states: { calls: { toolCallId: string }[] }[] = []
    const denied = vi.fn()
    const loader = createToolEvidenceLoader('Basic secret', (state) => states.push(state), denied)
    const previous = loader.load('session-a')
    await loader.load('session-b')
    oldResolve!(envelope(null, 403))
    await previous
    expect(states.at(-1)?.calls[0]?.toolCallId).toBe('call-b')
    expect(denied).not.toHaveBeenCalled()
  })
  it('卸载后中止请求且不提交迟到响应', async () => {
    let resolveCall: ((response: Response) => void) | undefined
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockReturnValueOnce(
          new Promise<Response>((resolve) => {
            resolveCall = resolve
          }),
        )
        .mockResolvedValueOnce(envelope([])),
    )
    const listener = vi.fn()
    const loader = createToolEvidenceLoader('Basic secret', listener)
    const pending = loader.load('session-a')
    const calls = listener.mock.calls.length
    loader.dispose()
    resolveCall!(envelope([call]))
    await pending
    expect(listener.mock.calls.length).toBe(calls)
  })
})
