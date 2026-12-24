import { mockSession } from './auth'
import { test, expect, type Page } from '@playwright/test'
const incident = {
  incidentId: 'graph-incident',
  title: '编排恢复验证事件',
  severity: 'SEV2',
  status: 'OPEN',
  service: 'order-service',
  environment: 'dev',
  cluster: 'local',
  namespace: 'graph',
  alertCount: 1,
  version: 1,
  assigneeId: null,
  firstOccurredAt: '2026-11-06T01:00:00Z',
  lastObservedAt: '2026-11-06T01:10:00Z',
}
const snapshot = { incident, alerts: [], totalAlerts: 1, includedAlerts: 1, truncated: false }
const session = {
  sessionId: 'graph-session',
  incidentId: incident.incidentId,
  status: 'PARTIAL',
  stage: 'PARTIAL',
  requestedBy: 'admin',
  createdAt: '2026-11-06T01:11:00Z',
  completedAt: '2026-11-06T01:12:00Z',
  errorCode: null,
  retryOf: null,
  attempt: 1,
  model: 'fixture',
  provider: 'LOCAL',
  promptVersion: 'graph-v1',
  snapshot,
  evidence: [],
  feedback: null,
  evidenceCurrent: true,
  report: {
    summary: '编排报告保密摘要',
    possibleCauses: [],
    troubleshootingSteps: [],
    knowledgeSources: [],
    limitations: [],
  },
}
const graph = {
  graphVersion: 'diagnosis-checkpoint-v1',
  node: 'FINALIZE',
  status: 'PARTIAL',
  fencingToken: 2,
  toolReservations: 6,
  modelReservations: 1,
  stepCount: 5,
  maxTools: 8,
  maxModels: 3,
  maxSteps: 8,
  deadlineAt: '2026-11-06T01:14:00Z',
  version: 9,
  steps: [
    {
      stepId: 'step-1',
      node: 'RETRIEVE_KB',
      attempt: 1,
      status: 'COMPLETED',
      fencingToken: 1,
      startedAt: '2026-11-06T01:11:00Z',
      completedAt: '2026-11-06T01:11:01Z',
      errorCode: null,
    },
    {
      stepId: 'step-2',
      node: 'RUN_TOOLS',
      attempt: 1,
      status: 'INTERRUPTED',
      fencingToken: 1,
      startedAt: '2026-11-06T01:11:01Z',
      completedAt: '2026-11-06T01:11:02Z',
      errorCode: 'GRAPH_INTERRUPTED',
    },
    {
      stepId: 'step-3',
      node: 'FINALIZE',
      attempt: 2,
      status: 'COMPLETED',
      fencingToken: 2,
      startedAt: '2026-11-06T01:12:00Z',
      completedAt: '2026-11-06T01:12:01Z',
      errorCode: null,
    },
  ],
}
async function setup(
  page: Page,
  view: typeof graph | null,
  denied: () => boolean = () => false,
): Promise<void> {
  await page.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    expect(route.request().headers().authorization).toBe('Bearer browser-test-session')
    if (path.endsWith('/steps'))
      return route.fulfill(
        denied()
          ? { status: 403, json: { code: 'SCOPE_DENIED' } }
          : { json: { code: 'OK', data: view } },
      )
    if (path.endsWith('/tool-targets') || path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    const data = path.endsWith('/diagnosis-preview')
      ? snapshot
      : path.endsWith('/diagnoses')
        ? [session]
        : path.endsWith('/diagnoses/' + session.sessionId)
          ? session
          : path.endsWith('/incidents/' + incident.incidentId)
            ? incident
            : ['/timeline', '/alerts'].some((suffix) => path.endsWith(suffix))
              ? { items: [], total: 0, page: 1, size: 20 }
              : ['/tool-calls', '/evidence'].some((suffix) =>
                  path.endsWith(suffix),
                )
              ? []
              : { items: [incident], total: 1, page: 1, size: 20 }
    return route.fulfill({ json: { code: 'OK', data } })
  })
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  await page.getByRole('button', { name: 'AI 诊断', exact: true }).click()
}
test('编排预算、检查点与中断历史可见，撤权后整份诊断清除', async ({ page }) => {
  let denied = false
  await setup(page, graph, () => denied)
  const panel = page.getByRole('region', { name: '诊断编排记录' })
  await expect(panel.getByText(graph.graphVersion, { exact: true })).toBeVisible()
  await expect(panel.getByText('6 / 8', { exact: true })).toBeVisible()
  await expect(panel.getByText('1 / 3', { exact: true })).toBeVisible()
  await expect(
    panel.getByText('工具额度按批次预占，不代表实际外呼次数', { exact: false }),
  ).toBeVisible()
  await expect(panel.getByText('执行中断', { exact: true })).toBeVisible()
  await expect(page.getByText(session.report.summary, { exact: true })).toBeVisible()
  await page.setViewportSize({ width: 390, height: 844 })
  expect(await panel.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true)
  await panel.getByRole('button', { name: '刷新编排记录' }).scrollIntoViewIfNeeded()
  await page.screenshot({ path: 'test-results/diagnosis-graph-mobile.png', fullPage: true })
  denied = true
  await panel.getByRole('button', { name: '刷新编排记录' }).click()
  await expect(page.getByText(session.report.summary, { exact: true })).toHaveCount(0)
  await expect(panel.getByText(graph.graphVersion, { exact: true })).toHaveCount(0)
})
test('旧会话没有检查点时说明未生成，不冒充成功或失败', async ({ page }) => {
  await setup(page, null)
  const panel = page.getByRole('region', { name: '诊断编排记录' })
  await expect(
    panel.getByText('此会话尚未生成编排记录，或属于启用检查点之前的历史诊断。'),
  ).toBeVisible()
  await expect(page.getByText(session.report.summary, { exact: true })).toBeVisible()
  await expect(panel.getByText('诊断编排记录格式不正确')).toHaveCount(0)
})

test('受控查询展示逐工具节点和预算口径', async ({ page }) => {
  const adaptive = {
    ...graph,
    graphVersion: 'readonly-adaptive-v1',
    node: 'RUN_TOOL_QUERY_METRICS',
    steps: [{ ...graph.steps[0]!, node: 'CHECK_EVIDENCE_HEALTH_CHECK' }],
  }
  await setup(page, adaptive)
  const panel = page.getByRole('region', { name: '诊断编排记录' })
  await expect(panel.getByText('查询指标', { exact: true })).toBeVisible()
  await expect(panel.getByText('核对证据：健康', { exact: true })).toBeVisible()
  await expect(panel.getByText('工具额度在每次查询前预占', { exact: false })).toBeVisible()
  await expect(panel.getByText('当前按固定工具批次执行', { exact: false })).toHaveCount(0)
})
