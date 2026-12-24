import { mockSession } from './auth'
import { test, expect, type Page } from '@playwright/test'
const incident = {
  incidentId: 'tools-incident',
  title: '工具证据测试事件',
  severity: 'SEV2',
  status: 'OPEN',
  service: 'order-service',
  environment: 'dev',
  cluster: 'local',
  namespace: 'tools',
  alertCount: 1,
  version: 1,
  assigneeId: null,
  firstOccurredAt: '2026-10-31T01:00:00Z',
  lastObservedAt: '2026-10-31T01:10:00Z',
}
const snapshot = { incident, alerts: [], totalAlerts: 1, includedAlerts: 1, truncated: false }
const summary = '仅供人工验证的诊断摘要'
const session = {
  sessionId: 'tools-session',
  incidentId: incident.incidentId,
  status: 'COMPLETED',
  stage: 'COMPLETED',
  requestedBy: 'admin',
  createdAt: '2026-10-31T01:11:00Z',
  completedAt: '2026-10-31T01:12:00Z',
  errorCode: null,
  retryOf: null,
  attempt: 1,
  model: 'fixture',
  provider: 'LOCAL',
  promptVersion: 'tools-v1',
  snapshot,
  evidence: [],
  feedback: null,
  evidenceCurrent: true,
  report: {
    summary,
    possibleCauses: [],
    troubleshootingSteps: [],
    knowledgeSources: [],
    toolSources: [
      {
        evidenceId: 'evidence-1',
        toolCallId: 'call-1',
        sourceType: 'JVM_SNAPSHOT',
        origin: 'REAL_LOCAL',
        summary: '当前进程快照，不是十分钟统计',
        queryStartAt: '2026-10-31T01:00:00Z',
        queryEndAt: '2026-10-31T01:10:00Z',
        observedAt: '2026-10-31T01:11:00Z',
      },
    ],
    limitations: ['仍需人工确认'],
  },
}
const call = {
  toolCallId: 'call-1',
  sessionId: session.sessionId,
  incidentId: incident.incidentId,
  requestedBy: 'admin',
  targetId: 'target-1',
  targetVersion: 2,
  service: 'order-service',
  environment: 'dev',
  tool: 'query_metrics',
  status: 'SUCCESS',
  errorCode: null,
  sourceType: 'JVM_SNAPSHOT',
  origin: 'REAL_LOCAL',
  summary: '当前堆内存快照',
  queryStartAt: '2026-10-31T01:00:00Z',
  queryEndAt: '2026-10-31T01:10:00Z',
  startedAt: '2026-10-31T01:11:00Z',
  completedAt: '2026-10-31T01:11:01Z',
  durationMs: 15,
  observations: [
    {
      name: 'jvm_heap_used_bytes',
      value: '123456',
      unit: 'bytes',
      observedAt: '2026-10-31T01:11:00Z',
      traceId: null,
    },
  ],
  current: true,
}
async function open(page: Page) {
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  await page.getByRole('button', { name: 'AI 诊断', exact: true }).click()
}
test('工具来源明确标注，失败不冒充成功，403清空工具与诊断内容', async ({ page }) => {
  let denied = false
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname
    expect(req.headers().authorization).toBe('Bearer browser-test-session')
    if (path.endsWith('/tool-targets') || path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    if (path.endsWith('/tool-calls'))
      return route.fulfill(
        denied
          ? { status: 403, json: { code: 'SCOPE_DENIED' } }
          : {
              json: {
                code: 'OK',
                data: [
                  call,
                  {
                    ...call,
                    toolCallId: 'timeout',
                    tool: 'query_traces',
                    status: 'TIMEOUT',
                    origin: 'REAL_REMOTE',
                    observations: [],
                    summary: null,
                    errorCode: 'TOOL_TIMEOUT',
                  },
                  {
                    ...call,
                    toolCallId: 'not-configured',
                    tool: 'search_logs',
                    status: 'NOT_CONFIGURED',
                    origin: 'CONFIGURATION',
                    observations: [],
                    summary: null,
                    errorCode: 'TOOL_NOT_CONFIGURED',
                  },
                  {
                    ...call,
                    toolCallId: 'mock',
                    tool: 'health_check',
                    origin: 'MOCK',
                    observations: [],
                    summary: '演示结果',
                  },
                ],
              },
            },
      )
    let data: unknown
    if (path.endsWith('/evidence'))
      data = [
        {
          evidenceId: 'expired-log',
          sourceType: 'LOG_SAMPLE',
          origin: 'REAL_REMOTE',
          sensitivity: 'RESTRICTED',
          expiryAt: '2026-01-01T00:00:00Z',
          current: false,
          summary: null,
          observations: [],
        },
      ]
    else if (path.endsWith('/diagnosis-preview')) data = snapshot
    else if (path.endsWith('/diagnoses')) data = [session]
    else if (path.endsWith('/diagnoses/' + session.sessionId)) data = session
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/incidents/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await open(page)
  const panel = page.getByRole('region', { name: '只读工具证据' })
  await expect(panel.getByText('当前堆内存快照', { exact: true })).toBeVisible()
  await expect(panel.getByText('真实本地数据', { exact: true })).toBeVisible()
  await expect(panel.getByText('真实远程数据', { exact: true })).toBeHidden()
  await expect(panel.getByText('无可用观测', { exact: true })).toBeVisible()
  await expect(panel.getByText('配置证据', { exact: true })).toBeVisible()
  await expect(panel.getByText('模拟数据', { exact: true })).toBeVisible()
  await expect(panel.getByText('请求超时', { exact: true })).toBeVisible()
  await expect(panel.getByText('未配置', { exact: true })).toBeVisible()
  await expect(panel.getByText('123456 bytes', { exact: false })).toBeVisible()
  await expect(
    panel.getByText('查询链路追踪', { exact: true }).locator('..').getByText('读取成功'),
  ).toHaveCount(0)
  await expect(panel.getByText('服务工具目标配置 · 管理员', { exact: true })).toHaveCount(0)
  await expect(page.getByText(summary, { exact: true })).toBeVisible()
  await panel.getByText('当前堆内存快照', { exact: true }).scrollIntoViewIfNeeded()
  await page.screenshot({ path: 'test-results/tool-evidence-desktop.png', fullPage: true })
  await panel.getByText('统一证据记录（1）', { exact: true }).click()
  await expect(panel.getByText('敏感证据 · 仅管理员')).toBeVisible()
  await expect(panel.getByText(/有效至/)).toBeVisible()
  await expect(panel.getByText('证据已失效或不再授权，内容已隐藏。')).toBeVisible()
  denied = true
  await panel.getByRole('button', { name: '刷新工具证据', exact: true }).click()
  await expect(page.getByText(summary, { exact: true })).toHaveCount(0)
  await expect(page.getByText('123456 bytes', { exact: false })).toHaveCount(0)
})

test('管理员保存固定目标带版本且不触发诊断工具调用', async ({ page }) => {
  const target = {
    id: 'target-1',
    service: 'order-service',
    environment: 'dev',
    displayName: '本地订单服务',
    enabled: true,
    provider: 'HTTP',
    metricsUrl: 'http://127.0.0.1:9090/api/v1/query',
    tracesUrl: null,
    logsUrl: null,
    healthUrl: 'http://127.0.0.1:8080/actuator/health',
    externalServiceName: 'orders',
    logLabel: 'app',
    version: 2,
  }
  let writes = 0
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname
    let data: unknown
    if (path.endsWith('/tool-targets')) {
      if (req.method() === 'POST') {
        writes++
        const body = req.postDataJSON()
        expect(body.expectedVersion).toBe(2)
        expect(body.displayName).toBe('新版订单目标')
        expect(body).not.toHaveProperty('id')
        expect(body).not.toHaveProperty('version')
        expect(body).not.toHaveProperty('apiKey')
        data = { ...target, displayName: body.displayName, version: 3 }
      } else data = [target]
    } else if (path.endsWith('/tool-calls') || path.endsWith('/evidence')) data = []
    else if (path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    else if (path.endsWith('/diagnosis-preview')) data = snapshot
    else if (path.endsWith('/diagnoses')) {
      expect(req.method()).toBe('GET')
      data = [session]
    } else if (path.endsWith('/diagnoses/' + session.sessionId)) data = session
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/incidents/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await open(page)
  await page.getByText('服务工具目标配置 · 管理员', { exact: true }).click()
  await expect(page.getByLabel('显示名称', { exact: true })).toHaveValue('本地订单服务')
  await page.getByLabel('显示名称', { exact: true }).fill('新版订单目标')
  await page.getByRole('button', { name: '保存目标配置', exact: true }).click()
  await expect(
    page.getByText('目标配置已保存，新的诊断将使用此版本；历史证据仍保留原目标版本。', {
      exact: true,
    }),
  ).toBeVisible()
  expect(writes).toBe(1)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(page.getByLabel('显示名称', { exact: true })).toBeVisible()
  expect(
    await page.locator('.tool-evidence-panel').evaluate((el) => el.scrollWidth <= el.clientWidth),
  ).toBe(true)
  await page.screenshot({ path: 'test-results/tool-target-mobile.png', fullPage: true })
})
