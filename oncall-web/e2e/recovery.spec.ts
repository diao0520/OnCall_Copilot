import { mockSession } from './auth'
import { test, expect, type Page } from '@playwright/test'
const now = Date.now()
const incident = {
  incidentId: 'recovery-inc',
  title: '恢复窗口验证事件',
  severity: 'SEV2',
  status: 'MITIGATED',
  service: 'order-service',
  environment: 'dev',
  cluster: 'local',
  namespace: 'recovery',
  alertCount: 1,
  version: 4,
  assigneeId: 'operator',
  firstOccurredAt: new Date(now - 900000).toISOString(),
  lastObservedAt: new Date(now - 600000).toISOString(),
}
const rule = {
  ruleId: 'r1',
  version: 1,
  name: '连续CPU恢复窗口',
  service: 'order-service',
  environment: 'dev',
  selector: 'PROCESS_CPU_LOAD',
  unit: 'ratio',
  comparator: 'LTE',
  threshold: 0.8,
  windowSeconds: 30,
  sampleIntervalSeconds: 5,
  minCoverage: 0.9,
  maxSampleAgeSeconds: 60,
  validSeconds: 300,
  enabled: true,
  updatedAt: new Date(now).toISOString(),
}
async function setup(page: Page, result = 'UNKNOWN', initialStatus = 'WAITING_VERIFY') {
  let started = false,
    denied = false,
    status = initialStatus,
    version = 3
  const writes: { path: string; body: Record<string, unknown> }[] = []
  const order = () => ({
    workOrderId: 'w1',
    incidentId: incident.incidentId,
    approvalId: 'a',
    orderNo: 'WO-RECOVERY',
    title: '人工处置记录',
    severity: 'SEV2',
    service: 'order-service',
    environment: 'dev',
    purpose: 'PRIMARY',
    assigneeId: 'operator',
    solutionProposal: '仅人工执行',
    status,
    version,
    actualActions: '已人工核对',
    actionResult: '待验证',
    evidence: '处置证明',
    performedAt: new Date(now - 600000).toISOString(),
    createdBy: 'operator',
    createdAt: new Date(now - 900000).toISOString(),
    updatedAt: new Date(now).toISOString(),
    allowedActions: status === 'WAITING_VERIFY' ? ['RETURN_TO_PROGRESS'] : [],
  })
  const check = () => ({
    checkId: 'c1',
    workOrderId: 'w1',
    incidentId: incident.incidentId,
    ruleId: 'r1',
    ruleVersion: 1,
    status: 'COMPLETED',
    result,
    errorCode: result === 'UNKNOWN' ? 'RECOVERY_UNKNOWN' : null,
    windowStart: new Date(now - 30000).toISOString(),
    windowEnd: new Date(now).toISOString(),
    createdAt: new Date(now).toISOString(),
    completedAt: new Date(now).toISOString(),
    validUntil: new Date(now + 300000).toISOString(),
    observations:
      result === 'PASS'
        ? [
            {
              evidenceId: 'sample1',
              name: 'PROCESS_CPU_LOAD',
              value: 0.2,
              unit: 'ratio',
              observedAt: new Date(now).toISOString(),
              origin: 'REAL_REMOTE',
            },
          ]
        : [],
    current: true,
  })
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname
    if (denied && (path.includes('recovery-rules') || path.includes('recovery-checks')))
      return route.fulfill({ status: 403, json: { code: 'SCOPE_DENIED' } })
    if (req.method() === 'POST') {
      expect(req.headers()['idempotency-key']).toBeTruthy()
      expect(req.headers()['x-oncall-client']).toBe('web')
      const body = req.postDataJSON()
      writes.push({ path, body })
      if (path.endsWith('/recovery-checks')) {
        started = true
        return route.fulfill({ json: { code: 'OK', data: check() } })
      }
      if (path.endsWith('/recovery-actions')) {
        status = body.action === 'RESOLVE' ? 'RESOLVED' : 'CLOSED'
        version++
        return route.fulfill({ json: { code: 'OK', data: order() } })
      }
      if (path.endsWith('/recovery-rules'))
        return route.fulfill({ json: { code: 'OK', data: rule } })
    }
    const data = path.endsWith('/ticket-capabilities')
      ? {
          canRequest: true,
          canApprove: true,
          canExecute: true,
          canAssign: true,
          services: ['order-service'],
          environments: ['dev'],
          assignees: ['admin', 'operator'],
        }
      : path.endsWith('/auth/me')
        ? { username: 'admin' }
        : path.endsWith('/recovery-rules')
          ? [rule]
          : path.endsWith('/recovery-checks')
            ? started
              ? [check()]
              : []
            : path.endsWith('/work-orders/w1')
              ? order()
              : path.endsWith('/work-orders')
                ? [order()]
                : path.endsWith('/approvals')
                  ? []
                  : path.endsWith('/incidents/' + incident.incidentId)
                    ? incident
                    : path.endsWith('/incidents')
                      ? { items: [incident], total: 1, page: 1, size: 20 }
                      : path.endsWith('/timeline') || path.endsWith('/alerts')
                        ? { items: [], total: 0, page: 1, size: 20 }
                        : []
    return route.fulfill({ json: { code: 'OK', data } })
  })
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  await page.getByRole('button', { name: '审批与工单', exact: true }).click()
  await page.getByRole('button', { name: /人工处置记录 WO-RECOVERY/ }).click()
  return {
    writes,
    deny() {
      denied = true
    },
  }
}
test('UNKNOWN不能恢复或关闭，刷新只读且撤权清历史', async ({ page }) => {
  const state = await setup(page)
  const panel = page.getByRole('region', { name: '恢复验证与关闭' })
  await panel.getByRole('button', { name: '开始恢复验证', exact: true }).click()
  await expect(panel.getByRole('heading', { name: '无法确认', exact: true })).toBeVisible()
  await expect(panel.getByRole('button', { name: '标记工单恢复' })).toHaveCount(0)
  const count = state.writes.length
  await panel.getByRole('button', { name: '刷新恢复验证' }).click()
  expect(state.writes).toHaveLength(count)
  state.deny()
  await panel.getByRole('button', { name: '刷新恢复验证' }).click()
  await expect(panel.getByRole('heading', { name: '无法确认', exact: true })).toHaveCount(0)
})
test('当前PASS携带check和版本显式恢复，不能手填验证结果', async ({ page }) => {
  const state = await setup(page, 'PASS'),
    panel = page.getByRole('region', { name: '恢复验证与关闭' })
  await panel.getByRole('button', { name: '开始恢复验证', exact: true }).click()
  await expect(panel.getByRole('heading', { name: '连续窗口通过', exact: true })).toBeVisible()
  await expect(panel.getByLabel('确认恢复时间')).toHaveValue(/T\d{2}:\d{2}:\d{2}$/)
  await panel.getByLabel('处置总结 / 操作说明').fill('已核对完整窗口')
  await panel.getByLabel('客户影响说明').fill('测试服务短暂受影响')
  await panel.getByLabel('确认恢复时间').fill('2026-11-07T10:00:00')
  await panel.getByRole('button', { name: '标记工单恢复', exact: true }).click()
  await expect
    .poll(() => state.writes.filter((x) => x.path.endsWith('/recovery-actions')).length)
    .toBe(1)
  const action = state.writes.find((x) => x.path.endsWith('/recovery-actions'))!
  expect(action.body.checkId).toBe('c1')
  expect(action.body.expectedVersion).toBe(3)
  expect(action.body).not.toHaveProperty('result')
})
test('管理员规则登记只提交阈值配置，移动端展示完整验证区域', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const state = await setup(page),
    panel = page.getByRole('region', { name: '恢复验证与关闭' })
  await panel.getByRole('button', { name: '登记恢复规则' }).click()
  await panel.getByLabel('规则名称', { exact: true }).fill('CPU连续规则')
  await panel.getByRole('button', { name: '保存恢复规则' }).click()
  await expect
    .poll(() => state.writes.filter((x) => x.path.endsWith('/recovery-rules')).length)
    .toBe(1)
  const body = state.writes.find((x) => x.path.endsWith('/recovery-rules'))!.body
  expect(body.service).toBe('order-service')
  expect(body).not.toHaveProperty('observations')
  await panel.scrollIntoViewIfNeeded()
  await panel.screenshot({ path: 'test-results/recovery-mobile.png' })
  expect(await panel.evaluate((element) => element.scrollWidth <= element.clientWidth + 1)).toBe(
    true,
  )
})

test('已恢复工单可重验，UNKNOWN不能沿用旧PASS关闭', async ({ page }) => {
  const state = await setup(page, 'UNKNOWN', 'RESOLVED')
  const panel = page.getByRole('region', { name: '恢复验证与关闭' })
  await expect(panel.getByRole('button', { name: '开始恢复验证', exact: true })).toBeEnabled()
  await panel.getByRole('button', { name: '开始恢复验证', exact: true }).click()
  await expect(panel.getByRole('heading', { name: '无法确认', exact: true })).toBeVisible()
  expect(state.writes.filter((x) => x.path.endsWith('/recovery-checks'))).toHaveLength(1)
  await expect(panel.getByRole('button', { name: '关闭已恢复工单', exact: true })).toHaveCount(0)
})
