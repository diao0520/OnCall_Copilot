import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/client'
import {
  createDiagnosisRequest,
  diagnosisTerminal,
  diagnosisErrorMessage,
  diagnosisRequestErrorMessage,
  SseProgressDecoder,
  watchDiagnosisProgress,
} from '@/api/diagnosis'

afterEach(() => {
  vi.unstubAllGlobals()
  vi.useRealTimers()
})
describe('诊断进度事件解码', () => {
  it('缓冲跨块 JSON 和 CRLF，忽略心跳及重复事件', () => {
    const decoder = new SseProgressDecoder()
    expect(
      decoder.push(': heartbeat\r\nid: 1\r\nevent: progress\r\ndata: {"sequence":1,"status":"RETR'),
    ).toEqual([])
    const events = decoder.push('IEVING","stage":"检索知识","occurredAt":"now"}\r\n\r\n')
    expect(events).toHaveLength(1)
    expect(events[0]?.sequence).toBe(1)
    expect(
      decoder.push(
        'id: 1\ndata: {"sequence":1,"status":"RETRIEVING","stage":"重复","occurredAt":"now"}\n\n',
      ),
    ).toEqual([])
  })
  it('忽略无关事件并拒绝未知状态、序号不一致和超大事件', () => {
    expect(new SseProgressDecoder().push('event: heartbeat\ndata: {}\n\n')).toEqual([])
    expect(() =>
      new SseProgressDecoder().push('id: 1\ndata: {"sequence":1,"status":"EXECUTE"}\n\n'),
    ).toThrow()
    expect(() =>
      new SseProgressDecoder().push(
        'id: 2\ndata: {"sequence":1,"status":"QUEUED","stage":"排队","occurredAt":"now"}\n\n',
      ),
    ).toThrow()
    expect(() => new SseProgressDecoder().push('x'.repeat(65537))).toThrow()
  })
})
describe('诊断请求与重连', () => {
  it('网络失败重试保留同一幂等键，新诊断使用新键', async () => {
    const fetcher = vi
      .fn()
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ data: { sessionId: 's' } }), { status: 202 }),
      )
    vi.stubGlobal('fetch', fetcher)
    const request = createDiagnosisRequest('Basic opaque', 'inc', 4)
    await expect(request.submit()).rejects.toBeInstanceOf(ApiError)
    await request.submit()
    const first = new Headers(fetcher.mock.calls[0]?.[1].headers)
    const second = new Headers(fetcher.mock.calls[1]?.[1].headers)
    expect(first.get('Idempotency-Key')).toBe(second.get('Idempotency-Key'))
    expect(createDiagnosisRequest('Basic opaque', 'inc', 4).key).not.toBe(request.key)
    expect(fetcher.mock.calls[1]?.[1].body).toBe('{"expectedVersion":4}')
  })
  it('SSE断连仅重连GET，携带认证与事件游标，结束后刷新持久化报告', async () => {
    const event =
      'id: 3\nevent: progress\ndata: {"sequence":3,"status":"GENERATING","stage":"分析","occurredAt":"now"}\n\n'
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce(
        new Response(event, { headers: { 'Content-Type': 'text/event-stream' } }),
      )
      .mockResolvedValueOnce(new Response('', { headers: { 'Content-Type': 'text/event-stream' } }))
    vi.stubGlobal('fetch', fetcher)
    const refresh = vi.fn().mockResolvedValueOnce(false).mockResolvedValueOnce(true)
    const progress = vi.fn()
    await watchDiagnosisProgress({
      sessionId: 's',
      authorization: 'Basic opaque',
      signal: new AbortController().signal,
      onProgress: progress,
      refresh,
      wait: async () => {},
    })
    expect(fetcher).toHaveBeenCalledTimes(2)
    expect(fetcher.mock.calls[1]?.[0]).toContain('after=3')
    expect(new Headers(fetcher.mock.calls[1]?.[1].headers).get('Authorization')).toBe(
      'Basic opaque',
    )
    expect(new Headers(fetcher.mock.calls[1]?.[1].headers).get('Last-Event-ID')).toBe('3')
    expect(fetcher.mock.calls.every((call) => !call[1].method || call[1].method === 'GET')).toBe(
      true,
    )
    expect(progress).toHaveBeenCalledTimes(1)
  })
  it('认证失效终止重连，主动关闭不发出新请求', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('', { status: 401 })))
    await expect(
      watchDiagnosisProgress({
        sessionId: 's',
        authorization: 'Basic opaque',
        signal: new AbortController().signal,
        onProgress: vi.fn(),
        refresh: vi.fn(),
      }),
    ).rejects.toMatchObject({ status: 401 })
    const control = new AbortController()
    control.abort()
    const fetcher = vi.fn()
    vi.stubGlobal('fetch', fetcher)
    await watchDiagnosisProgress({
      sessionId: 's',
      authorization: 'Basic opaque',
      signal: control.signal,
      onProgress: vi.fn(),
      refresh: vi.fn(),
    })
    expect(fetcher).not.toHaveBeenCalled()
  })
  it('失败、部分结果和取消均视为终态', () => {
    for (const status of ['COMPLETED', 'FAILED', 'PARTIAL', 'CANCELLED'])
      expect(diagnosisTerminal(status)).toBe(true)
    for (const status of ['QUEUED', 'RETRIEVING', 'GENERATING'])
      expect(diagnosisTerminal(status)).toBe(false)
  })
})

it('正常EOF使用默认等待后重连，并在取消时释放等待', async () => {
  vi.useFakeTimers()
  const fetcher = vi
    .fn()
    .mockImplementation(
      async () =>
        new Response(': heartbeat\n\n', { headers: { 'Content-Type': 'text/event-stream' } }),
    )
  vi.stubGlobal('fetch', fetcher)
  const control = new AbortController(),
    refresh = vi.fn().mockResolvedValue(false)
  const pending = watchDiagnosisProgress({
    sessionId: 's',
    authorization: 'Basic x',
    signal: control.signal,
    onProgress: vi.fn(),
    refresh,
  })
  await vi.advanceTimersByTimeAsync(1000)
  expect(fetcher.mock.calls.length).toBeGreaterThanOrEqual(2)
  control.abort()
  await pending
})
it('网络和状态刷新暂时失败时只重连，权限失败立即停止', async () => {
  const control = new AbortController(),
    reconnecting = vi.fn(),
    refresh = vi.fn().mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce(true)
  const fetcher = vi
    .fn()
    .mockRejectedValueOnce(new Error('offline'))
    .mockResolvedValueOnce(new Response('', { headers: { 'Content-Type': 'text/event-stream' } }))
  vi.stubGlobal('fetch', fetcher)
  const waits: number[] = []
  await watchDiagnosisProgress({
    sessionId: 's',
    authorization: 'Basic x',
    signal: control.signal,
    onProgress: vi.fn(),
    refresh,
    onReconnecting: reconnecting,
    wait: async (ms) => {
      waits.push(ms)
    },
  })
  expect(waits).toEqual([4000])
  expect(reconnecting).toHaveBeenCalledWith(true)
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValue(new Response('', { headers: { 'Content-Type': 'text/event-stream' } })),
  )
  await expect(
    watchDiagnosisProgress({
      sessionId: 's',
      authorization: 'Basic x',
      signal: control.signal,
      onProgress: vi.fn(),
      refresh: async () => {
        throw new ApiError(403, 'FORBIDDEN', '无权读取')
      },
    }),
  ).rejects.toMatchObject({ status: 403 })
})
it('进度格式无效时从持久化状态恢复，取消中的网络请求终止重连', async () => {
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValue(new Response('{}', { headers: { 'Content-Type': 'application/json' } })),
  )
  const refresh = vi.fn().mockResolvedValue(true)
  await watchDiagnosisProgress({
    sessionId: 's',
    authorization: 'Basic x',
    signal: new AbortController().signal,
    onProgress: vi.fn(),
    refresh,
  })
  expect(refresh).toHaveBeenCalledTimes(1)
  const control = new AbortController()
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation(async () => {
      control.abort()
      throw new Error('cancelled')
    }),
  )
  await watchDiagnosisProgress({
    sessionId: 's',
    authorization: 'Basic x',
    signal: control.signal,
    onProgress: vi.fn(),
    refresh,
  })
  expect(refresh).toHaveBeenCalledTimes(1)
})
it('重试保留来源会话，并拒绝原型字段作为诊断状态', async () => {
  const fetcher = vi
    .fn()
    .mockResolvedValue(new Response(JSON.stringify({ data: { sessionId: 'new' } })))
  vi.stubGlobal('fetch', fetcher)
  await createDiagnosisRequest('Basic x', 'incident/1', 9, 'old-session').submit()
  expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/incidents/incident%2F1/diagnoses')
  expect(fetcher.mock.calls[0]?.[1].body).toBe('{"expectedVersion":9,"retryOf":"old-session"}')
  expect(() =>
    new SseProgressDecoder().push(
      'id: 1\ndata: {"sequence":1,"status":"constructor","stage":"x","occurredAt":"now"}\n\n',
    ),
  ).toThrow()
  expect(() => new SseProgressDecoder().push('data: null\n\n')).toThrow()
})

describe('诊断失败的安全提示', () => {
  it('结构和引用失败使用固定中文说明', () => {
    const codes = [
      'DIAGNOSIS_REPORT_EMPTY',
      'DIAGNOSIS_REPORT_TOO_LARGE',
      'DIAGNOSIS_REPORT_JSON_INVALID',
      'DIAGNOSIS_REPORT_JSON_TRAILING',
      'DIAGNOSIS_REPORT_FIELDS_INVALID',
      'DIAGNOSIS_REPORT_ARRAY_INVALID',
      'DIAGNOSIS_REPORT_TEXT_INVALID',
      'DIAGNOSIS_REPORT_ENUM_INVALID',
      'DIAGNOSIS_REPORT_STEP_ORDER_INVALID',
      'DIAGNOSIS_REPORT_REFERENCE_UNKNOWN',
      'DIAGNOSIS_REPORT_REFERENCE_DUPLICATE',
      'DIAGNOSIS_REPORT_EVIDENCE_INVALID',
    ]
    for (const code of codes) {
      const message = diagnosisErrorMessage(code)
      expect(message).toMatch(/[\u4e00-\u9fff]/)
      expect(message).not.toContain('暂时无法完成诊断，请核对服务和任务状态后重试。')
      expect(message).not.toContain(code)
    }
    expect(diagnosisErrorMessage('DIAGNOSIS_REPORT_REFERENCE_UNKNOWN')).toContain('授权')
    expect(diagnosisErrorMessage('DIAGNOSIS_REPORT_REFERENCE_DUPLICATE')).toContain('重复')
  })
  it('已有 Runbook 但根因未确认时提示证据不足', () => {
    expect(diagnosisErrorMessage('DIAGNOSIS_EVIDENCE_INSUFFICIENT')).toBe(
      '已有可参考的 Runbook，现有证据仍不足以确认根因。',
    )
  })
  it('未知值、空值与原型键使用兜底，不反射输入内容', () => {
    const expected = '暂时无法完成诊断，请核对服务和任务状态后重试。'
    for (const value of [
      null,
      '',
      'DIAGNOSIS_REPORT_SECRET=<script>private</script>',
      '__proto__',
      'constructor',
    ]) {
      expect(diagnosisErrorMessage(value)).toBe(expected)
    }
  })
  it('配额与冷却类的请求错误给出可操作说明并附带请求编号', () => {
    const cases: Array<[string, RegExp]> = [
      ['DIAGNOSIS_USER_DAILY_LIMIT', /今日诊断次数/],
      ['DIAGNOSIS_ENVIRONMENT_DAILY_LIMIT', /当前环境今日诊断次数/],
      ['DIAGNOSIS_TEAM_DAILY_LIMIT', /所属团队今日诊断次数/],
      ['DIAGNOSIS_INCIDENT_COOLDOWN', /冷却时间/],
      ['DIAGNOSIS_INCIDENT_RATE_LIMIT', /近一小时/],
      ['DIAGNOSIS_QUEUE_FULL', /队列已满/],
      ['DIAGNOSIS_RETRY_LIMIT', /3 次/],
      ['AGENT_BUDGET_EXCEEDED', /成本预算已达上限/],
    ]
    for (const [code, pattern] of cases) {
      const message = diagnosisRequestErrorMessage(new ApiError(429, code, '诊断请求未完成'))
      expect(message).toMatch(pattern)
      expect(message).not.toContain(code)
      expect(message).not.toContain('诊断请求未完成')
    }
    expect(
      diagnosisRequestErrorMessage(new ApiError(429, 'DIAGNOSIS_QUEUE_FULL', 'x', 'req-42')),
    ).toContain('（请求编号：req-42）')
  })
  it('非 ApiError 或未收录的错误码沿用通用错误展示', () => {
    expect(diagnosisRequestErrorMessage(new Error('网络中断'))).toBe('网络中断')
    expect(diagnosisRequestErrorMessage('boom')).toBe('操作失败，请稍后重试')
    const other = new ApiError(500, 'INTERNAL_ERROR', '服务内部错误', 'req-7')
    expect(diagnosisRequestErrorMessage(other)).toBe('服务内部错误（请求编号：req-7）')
  })
})
it('心跳维持原连接，工具和终态通过同一连接交付', async () => {
  vi.useFakeTimers()
  try {
    const encoder = new TextEncoder()
    let stream!: ReadableStreamDefaultController<Uint8Array>
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        stream = controller
      },
    })
    const fetcher = vi
      .fn()
      .mockResolvedValue(new Response(body, { headers: { 'Content-Type': 'text/event-stream' } }))
    vi.stubGlobal('fetch', fetcher)
    const refresh = vi.fn().mockResolvedValue(true)
    const onProgress = vi.fn()
    const pending = watchDiagnosisProgress({
      sessionId: 'session',
      authorization: 'Bearer opaque',
      signal: new AbortController().signal,
      onProgress,
      refresh,
    })
    await vi.advanceTimersByTimeAsync(20000)
    stream.enqueue(encoder.encode(':heartbeat\n\n'))
    await vi.advanceTimersByTimeAsync(20000)
    expect(fetcher).toHaveBeenCalledTimes(1)
    expect(fetcher.mock.calls[0]?.[1].signal.aborted).toBe(false)
    stream.enqueue(
      encoder.encode(
        'id:1\nevent:tool\ndata:{"sequence":1,"status":"RETRIEVING","stage":"TOOL_QUERY_METRICS_STARTED","occurredAt":"now"}\n\n' +
          'id:2\nevent:terminal\ndata:{"sequence":2,"status":"COMPLETED","stage":"COMPLETED","occurredAt":"now"}\n\n',
      ),
    )
    await pending
    expect(onProgress.mock.calls.map(([event]) => event.stage)).toEqual([
      'TOOL_QUERY_METRICS_STARTED',
      'COMPLETED',
    ])
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(fetcher).toHaveBeenCalledTimes(1)
  } finally {
    vi.useRealTimers()
  }
})
