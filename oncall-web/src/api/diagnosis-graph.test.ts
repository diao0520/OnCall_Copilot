import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/client'
import { diagnosisErrorMessage } from '@/api/diagnosis'
import { createGraphLoader, graphNodeLabel, graphStatusLabel, graphDecisionLabel } from '@/api/diagnosis-graph'
import type { GraphState, GraphView } from '@/api/diagnosis-graph'

afterEach(() => vi.unstubAllGlobals())
const envelope = (data: unknown, status = 200) =>
  new Response(JSON.stringify({ code: status === 200 ? 'OK' : 'FORBIDDEN', data }), { status })
const graph: GraphView = {
  graphVersion: 'checkpoint-v1',
  node: 'RUN_TOOLS',
  status: 'RUNNING',
  fencingToken: 2,
  toolReservations: 6,
  modelReservations: 0,
  stepCount: 3,
  maxTools: 8,
  maxModels: 3,
  maxSteps: 8,
  deadlineAt: '2026-11-06T02:00:00Z',
  version: 3,
  steps: [
    {
      stepId: 'step-1',
      node: 'RUN_TOOLS',
      attempt: 1,
      status: 'RUNNING',
      fencingToken: 2,
      startedAt: '2026-11-06T01:59:00Z',
      completedAt: null,
      errorCode: null,
    },
  ],
}

describe('诊断编排记录安全读取', () => {
  it('只读固定端点，授权头不进入URL，预算保留预占语义', async () => {
    const fetcher = vi.fn().mockResolvedValue(envelope(graph))
    vi.stubGlobal('fetch', fetcher)
    const states: GraphState[] = []
    await createGraphLoader('Basic fixture', (state) => states.push(state)).load('session/a')
    expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/diagnoses/session%2Fa/steps')
    expect(fetcher.mock.calls[0]?.[1].headers.get('Authorization')).toBe('Basic fixture')
    expect(fetcher.mock.calls[0]?.[1].method).toBeUndefined()
    expect(states.at(-1)?.graph?.toolReservations).toBe(6)
  })
  it('null为旧会话或尚未调度，不冒充失败', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(envelope(null)))
    const states: GraphState[] = []
    await createGraphLoader('Basic fixture', (state) => states.push(state)).load('old')
    expect(states.at(-1)).toEqual({ loading: false, graph: null, error: '' })
  })
  it.each([401, 403, 404])('遇到%i清空记录并向父级报告', async (status) => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce(envelope(graph)).mockResolvedValueOnce(envelope(null, status)),
    )
    const states: GraphState[] = [],
      denied = vi.fn()
    const loader = createGraphLoader('Basic fixture', (state) => states.push(state), denied)
    await loader.load('a')
    await loader.load('a')
    expect(states.at(-1)?.graph).toBeNull()
    expect(denied).toHaveBeenCalledWith(expect.any(ApiError))
  })
  it('切换会话清空旧值，迟到成功与迟到403均不能改写当前状态', async () => {
    for (const response of [envelope(graph), envelope(null, 403)]) {
      let resolveOld: ((value: Response) => void) | undefined
      vi.stubGlobal(
        'fetch',
        vi
          .fn()
          .mockReturnValueOnce(
            new Promise<Response>((resolve) => {
              resolveOld = resolve
            }),
          )
          .mockResolvedValueOnce(envelope({ ...graph, graphVersion: 'new' })),
      )
      const states: GraphState[] = [],
        denied = vi.fn()
      const loader = createGraphLoader('Basic fixture', (state) => states.push(state), denied)
      const old = loader.load('old')
      const next = loader.load('new')
      expect(states.at(-1)?.graph).toBeNull()
      resolveOld!(response)
      await Promise.all([old, next])
      expect(states.at(-1)?.graph?.graphVersion).toBe('new')
      expect(denied).not.toHaveBeenCalled()
    }
  })
  it('卸载后迟到响应与新请求均不再提交', async () => {
    let resolveOld: ((value: Response) => void) | undefined
    const fetcher = vi.fn().mockReturnValue(
      new Promise<Response>((resolve) => {
        resolveOld = resolve
      }),
    )
    vi.stubGlobal('fetch', fetcher)
    const listener = vi.fn(),
      loader = createGraphLoader('Basic fixture', listener)
    const old = loader.load('a'),
      count = listener.mock.calls.length
    loader.dispose()
    resolveOld!(envelope(graph))
    await old
    await loader.load('b')
    expect(listener).toHaveBeenCalledTimes(count)
    expect(fetcher).toHaveBeenCalledTimes(1)
  })
  it('外部取消后清空且不提交迟到响应', async () => {
    let resolveOld: ((value: Response) => void) | undefined
    vi.stubGlobal(
      'fetch',
      vi.fn().mockReturnValue(
        new Promise<Response>((resolve) => {
          resolveOld = resolve
        }),
      ),
    )
    const control = new AbortController(),
      listener = vi.fn()
    const loader = createGraphLoader('Basic fixture', listener)
    const old = loader.load('a', control.signal)
    const count = listener.mock.calls.length
    control.abort()
    resolveOld!(envelope(graph))
    await old
    expect(listener).toHaveBeenCalledTimes(count)
  })
  it.each([
    { steps: [] },
    { ...graph, steps: {} },
    { ...graph, maxTools: -1 },
    { ...graph, steps: [{ ...graph.steps[0], startedAt: 1 }] },
  ])('拒绝异常响应结构', async (data) => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(envelope(data)))
    const states: GraphState[] = []
    await createGraphLoader('Basic fixture', (state) => states.push(state)).load('a')
    expect(states.at(-1)?.graph).toBeNull()
    expect(states.at(-1)?.error).toBe('诊断编排记录格式不正确')
  })
  it('节点和状态中文表达，未知值不冒充完成', () => {
    expect(graphNodeLabel('RUN_TOOLS')).toBe('采集只读工具')
    expect(graphNodeLabel('unknown')).toBe('未知节点')
    expect(graphStatusLabel('INTERRUPTED')).toBe('执行中断')
    expect(graphStatusLabel('unknown')).toBe('未知状态')
  })
})

it.each([
  'DIAGNOSIS_INVALID_TOOL_PLAN',
  'TOOL_SELECTION_INVALID',
  'DIAGNOSIS_GRAPH_VERSION_CHANGED',
  'DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED',
  'DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED',
  'DIAGNOSIS_GRAPH_NODE_RUNNING',
  'DIAGNOSIS_GRAPH_STALE_CLAIM',
  'DIAGNOSIS_EXECUTION_INTERRUPTED',
])('编排错误 %s 返回明确中文且不泄露内部状态码', (code) => {
  const message = diagnosisErrorMessage(code)
  expect(message).not.toContain(code)
  expect(message).not.toBe('暂时无法完成诊断，请核对服务健康状态后重试。')
})

it.each([
  ['PLAN', '规划只读查询'],
  ['SELECT_TOOL', '选择授权工具'],
  ['RUN_TOOL_QUERY_METRICS', '查询指标'],
  ['CHECK_EVIDENCE_HEALTH_CHECK', '核对证据：健康'],
  ['RUN_TOOL_SHELL', '未知节点'],
])('自适应节点 %s 受限展示', (node, label) => {
  expect(graphNodeLabel(node)).toBe(label)
})

it('证据分支展示固定摘要而非任意模型文字', () => {
  expect(graphDecisionLabel('STOP_SUFFICIENT_REMOTE')).toContain('远程观测')
  expect(graphDecisionLabel('MODEL_STOP_NO_LIVE_EVIDENCE')).toContain('尚无实时')
  expect(graphDecisionLabel('model private reasoning')).toBe('未知决策')
})
