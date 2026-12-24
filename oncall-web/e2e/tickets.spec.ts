import { mockSession } from './auth'
import { test, expect, type Page } from '@playwright/test'
import { expectSelected } from './ui'
const incident = {
  incidentId: 'ticket-inc',
  title: '工单验收事件',
  severity: 'SEV2',
  status: 'OPEN',
  service: 'order-service',
  environment: 'dev',
  cluster: 'local',
  namespace: 'tickets',
  alertCount: 1,
  version: 0,
  assigneeId: null,
  firstOccurredAt: '2026-11-06T01:00:00Z',
  lastObservedAt: '2026-11-06T01:10:00Z',
}
const payload = {
  title: '连接池人工排查',
  solutionProposal: '人工核查连接池指标',
  assigneeId: 'operator',
}
async function setup(page: Page, user = 'admin', expired = false) {
  let approved = expired,
    created = false,
    denied = false,
    orderStatus = 'CREATED',
    orderVersion = 0
  const writes: { path: string; body: Record<string, unknown> }[] = []
  const approval = () => ({
    approvalId: 'a1',
    incidentId: incident.incidentId,
    status: approved ? 'APPROVED' : 'PENDING',
    executionStatus: created ? 'SUCCEEDED' : 'NOT_STARTED',
    version: approved ? 1 : 0,
    approvedVersion: approved ? 1 : null,
    requestedBy: 'operator',
    originalPayload: payload,
    approvedPayload: approved ? payload : null,
    expiresAt: expired ? '2000-01-01T00:00:00Z' : '2099-01-01T00:00:00Z',
    workOrderId: created ? 'w1' : null,
  })
  const order = () => ({
    workOrderId: 'w1',
    incidentId: incident.incidentId,
    approvalId: 'a1',
    orderNo: 'WO-0001',
    title: payload.title,
    severity: 'SEV2',
    service: 'order-service',
    environment: 'dev',
    assigneeId: 'operator',
    solutionProposal: payload.solutionProposal,
    status: orderStatus,
    version: orderVersion,
    allowedActions:
      orderStatus === 'CREATED'
        ? ['ASSIGN']
        : orderStatus === 'ASSIGNED'
          ? ['START']
          : orderStatus === 'IN_PROGRESS'
            ? ['SUBMIT_FOR_VERIFICATION']
            : ['RETURN_TO_PROGRESS'],
  })
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname
    if (path.endsWith('/ticket-capabilities'))
      return route.fulfill(
        denied
          ? { status: 403, json: { code: 'SCOPE_DENIED' } }
          : {
              json: {
                code: 'OK',
                data: {
                  canRequest: true,
                  canApprove: user === 'admin',
                  canExecute: true,
                  canAssign: user === 'admin',
                  services: ['order-service'],
                  environments: ['dev'],
                  assignees: ['operator', 'admin'],
                },
              },
            },
      )
    if (path.endsWith('/auth/me'))
      return route.fulfill({ json: { code: 'OK', data: { username: user } } })
    if (req.method() === 'POST') {
      expect(req.headers()['idempotency-key']).toBeTruthy()
      expect(req.headers()['x-oncall-client']).toBe('web')
      const body = req.postDataJSON()
      writes.push({ path, body })
      if (path.endsWith('/decisions')) {
        approved = true
        return route.fulfill({ json: { code: 'OK', data: approval() } })
      }
      if (path === '/api/v1/work-orders') {
        created = true
        return route.fulfill({ status: 201, json: { code: 'OK', data: order() } })
      }
      if (path.endsWith('/actions')) {
        orderStatus =
          body.action === 'ASSIGN'
            ? 'ASSIGNED'
            : body.action === 'START'
              ? 'IN_PROGRESS'
              : 'WAITING_VERIFY'
        orderVersion++
        return route.fulfill({ json: { code: 'OK', data: order() } })
      }
      if (path === '/api/v1/approvals')
        return route.fulfill({ status: 201, json: { code: 'OK', data: approval() } })
    }
    const data =
      path === '/api/v1/approvals'
        ? [approval()]
        : path === '/api/v1/approvals/a1'
          ? approval()
          : path === '/api/v1/work-orders'
            ? created
              ? [order()]
              : []
            : path === '/api/v1/work-orders/w1'
              ? order()
              : path === '/api/v1/incidents/ticket-inc'
                ? incident
                : path === '/api/v1/incidents'
                  ? { items: [incident], total: 1, page: 1, size: 20 }
                  : path.endsWith('/timeline') || path.endsWith('/alerts')
                    ? { items: [], total: 0, page: 1, size: 20 }
                    : []
    return route.fulfill({ json: { code: 'OK', data } })
  })
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill(user)
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  await page.getByRole('button', { name: '审批与工单', exact: true }).click()
  return {
    writes,
    deny() {
      denied = true
    },
  }
}
test('批准与创建分开，工单流转留记录，撤权清理', async ({ page }) => {
  const state = await setup(page)
  const panel = page.getByRole('region', { name: '人工审批与工单' })
  await panel.getByRole('button', { name: payload.title + ' 待审批 · operator' }).click()
  await panel.getByLabel('审批或取消说明').fill('确认人工处置方案')
  await panel.getByRole('button', { name: '批准申请', exact: true }).click()
  await expect(panel.getByRole('button', { name: '创建工单', exact: true })).toBeVisible()
  expect(state.writes.filter((x) => x.path === '/api/v1/work-orders')).toHaveLength(0)
  await panel.getByRole('button', { name: '创建工单', exact: true }).click()
  await expect(panel.getByRole('heading', { name: 'WO-0001 · ' + payload.title })).toBeVisible()
  await panel.getByLabel('流转说明').fill('分派处理')
  await panel.getByRole('button', { name: '保存工单流转' }).click()
  await expectSelected(panel, '流转动作', '开始处理')
  await panel.getByLabel('流转说明').fill('人工开始')
  await panel.getByRole('button', { name: '保存工单流转' }).click()
  await expectSelected(panel, '流转动作', '提交恢复验证')
  await panel.getByLabel('实际修复措施').fill('人工调整测试配置')
  await panel.getByLabel('实际执行结果').fill('等待连续验证')
  await panel.getByLabel('处置证据').fill('证据001')
  await panel.getByLabel('实际执行时间').fill('2026-11-06T10:00')
  await panel.getByLabel('流转说明').fill('提交验证')
  await panel.getByRole('button', { name: '保存工单流转' }).click()
  await expect(panel.getByText('等待恢复验证 · 责任人 operator · 版本 3')).toBeVisible()
  expect(state.writes.at(-1)?.body.actualActions).toBe('人工调整测试配置')
  state.deny()
  await panel.getByRole('button', { name: '刷新审批与工单' }).click()
  await expect(panel.getByRole('heading', { name: 'WO-0001 · ' + payload.title })).toHaveCount(0)
})
test('本人申请无批准入口且过期批准无创建入口', async ({ page }) => {
  await setup(page, 'operator')
  const panel = page.getByRole('region', { name: '人工审批与工单' })
  await panel.getByRole('button', { name: payload.title + ' 待审批 · operator' }).click()
  await expect(panel.getByRole('button', { name: '批准申请', exact: true })).toHaveCount(0)
  await expect(panel.getByRole('button', { name: '取消申请', exact: true })).toBeVisible()
})
test('过期审批无法执行创建', async ({ page }) => {
  await setup(page, 'admin', true)
  const panel = page.getByRole('region', { name: '人工审批与工单' })
  await panel.getByRole('button', { name: payload.title + ' 已批准 · operator' }).click()
  await expect(panel.getByRole('button', { name: '创建工单', exact: true })).toHaveCount(0)
})

test('移动端审批面板可读且无水平溢出', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await setup(page)
  const panel = page.getByRole('region', { name: '人工审批与工单' })
  await panel.getByRole('heading', { name: '人工审批与工单', exact: true }).scrollIntoViewIfNeeded()
  await expect(panel.getByRole('heading', { name: '提交工单草案' })).toBeVisible()
  expect(await panel.evaluate((element) => element.scrollWidth <= element.clientWidth + 1)).toBe(
    true,
  )
  await panel.evaluate((element) => element.scrollIntoView({ block: 'start' }))
  await page.waitForTimeout(150)
  await page.screenshot({ path: 'test-results/tickets-mobile.png', fullPage: false })
})
