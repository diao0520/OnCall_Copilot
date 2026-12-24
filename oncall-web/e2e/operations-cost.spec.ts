import { expect, test } from '@playwright/test'
import { pickOption } from './ui'
import { mockSession } from './auth'

async function login(page: import('@playwright/test').Page) {
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
}

function budgetPayload(overrides: Record<string, unknown> = {}) {
  return {
    enabled: false,
    state: 'DISABLED',
    currency: 'USD',
    dailyCostLimit: null,
    warnPercent: 80,
    warnThreshold: null,
    usedLast24Hours: null,
    usedPercent: null,
    remaining: null,
    pricedReports: 0,
    unpricedReports: 0,
    windowHours: 24,
    windowStart: '2026-12-22T12:00:00Z',
    evaluatedAt: '2026-12-22T12:00:00Z',
    ...overrides,
  }
}

const warningBudget = budgetPayload({
  enabled: true,
  state: 'WARNING',
  dailyCostLimit: 10,
  warnThreshold: 8,
  usedLast24Hours: 8,
  usedPercent: 80,
  remaining: 2,
  pricedReports: 1,
  unpricedReports: 1,
})

test('管理员在运营看板查看模型成本，估算与实际分列且不跨币种合并', async ({ page }) => {
  let costQuery: URLSearchParams | undefined
  let budgetRequests = 0
  await page.route('**/api/v1/operations/incidents?*', (route) =>
    route.fulfill({
      json: {
        data: {
          groups: [
            {
              service: 'order-service',
              environment: 'dev',
              incidents: 1,
              active: 1,
              closed: 0,
              acknowledgementSamples: 1,
              mttaSeconds: 12,
              recoverySamples: 0,
              mttrSeconds: null,
            },
          ],
        },
      },
    }),
  )
  await page.route('**/api/v1/analytics/cost?*', (route) => {
    costQuery = new URL(route.request().url()).searchParams
    return route.fulfill({
      json: {
        data: [
          {
            sessionId: null,
            model: 'gpt-4o-mini',
            provider: 'EXTERNAL',
            calls: 3,
            inputTokenReports: 2,
            outputTokenReports: 2,
            inputTokens: 120000,
            outputTokens: 4500,
            estimateReports: 3,
            costEstimate: 1.25,
            estimateCurrency: 'USD',
            actualReports: 2,
            costActual: 2.75,
            actualCurrency: 'EUR',
          },
          {
            sessionId: null,
            model: 'local-qwen',
            provider: 'LOCAL',
            calls: 1,
            inputTokenReports: 1,
            outputTokenReports: 1,
            inputTokens: 4000,
            outputTokens: 200,
            estimateReports: 0,
            costEstimate: null,
            estimateCurrency: null,
            actualReports: 0,
            costActual: null,
            actualCurrency: null,
          },
        ],
      },
    })
  })
  await page.route('**/api/v1/analytics/budget', (route) => {
    budgetRequests += 1
    return route.fulfill({ json: { data: warningBudget } })
  })
  await mockSession(page)
  await page.goto('/#/operations')
  await login(page)
  await expect(page.getByRole('heading', { name: '模型成本' })).toBeVisible()
  await expect.poll(() => costQuery?.get('groupBy')).toBe('model')
  expect(costQuery?.get('days')).toBe('7')
  await expect.poll(() => budgetRequests).toBeGreaterThanOrEqual(1)

  const panel = page.getByLabel('模型成本面板')
  const budgetPanel = panel.getByLabel('诊断成本预算概览')
  await expect(budgetPanel.getByText('预警', { exact: true })).toBeVisible()
  await expect(budgetPanel).toContainText('8.00 USD')
  await expect(budgetPanel).toContainText('10.00 USD')
  await expect(budgetPanel).toContainText('80%')
  await expect(budgetPanel).toContainText('2.00 USD')
  await expect(budgetPanel).toContainText('预警通知')
  await expect(budgetPanel).toContainText('未计入估算的记录')
  await expect(budgetPanel).toContainText('1 条（无单价或其他币种）')
  const priced = panel.getByRole('row').filter({ hasText: 'gpt-4o-mini' })
  await expect(priced).toContainText('120,000')
  // 估算按 USD、实际按 EUR 分列，金额保留原币种，不做汇率换算
  await expect(priced).toContainText('1.25 USD')
  await expect(priced).toContainText('2.75 EUR')

  const local = panel.getByRole('row').filter({ hasText: 'local-qwen' })
  await expect(local).toContainText('无估算')
  await expect(local).toContainText('无实际回执')
  // 覆盖概览按台账行累加：3 次调用有估算、2 次有实际回执
  const summary = panel.getByLabel('成本覆盖概览')
  await expect(summary).toContainText('4')
  await expect(summary.getByText('有实际回执').locator('xpath=..')).toContainText('2')
  await expect(summary.getByText('有成本估算').locator('xpath=..')).toContainText('3')

  await pickOption(panel, '成本分组', '按会话')
  await expect.poll(() => costQuery?.get('groupBy')).toBe('session')
  await pickOption(panel, '成本统计天数', '最近 30 天')
  await expect.poll(() => costQuery?.get('days')).toBe('30')
})

test('成本面板按 UUID 校验会话 ID，非法输入不发请求', async ({ page }) => {
  let costRequests = 0
  await page.route('**/api/v1/operations/incidents?*', (route) =>
    route.fulfill({ json: { data: { groups: [] } } }),
  )
  await page.route('**/api/v1/analytics/cost?*', (route) => {
    costRequests += 1
    return route.fulfill({ json: { data: [] } })
  })
  await page.route('**/api/v1/analytics/budget', (route) =>
    route.fulfill({ json: { data: budgetPayload() } }),
  )
  await mockSession(page)
  await page.goto('/#/operations')
  await login(page)
  await expect.poll(() => costRequests).toBe(1)

  const panel = page.getByLabel('模型成本面板')
  await panel.getByLabel('会话 ID（可选）').fill('not-a-uuid')
  await panel.getByRole('button', { name: '刷新成本' }).click()
  await expect(panel.getByRole('alert')).toContainText('UUID')
  await expect.poll(() => costRequests).toBe(1)

  await panel.getByLabel('会话 ID（可选）').fill('123e4567-e89b-12d3-a456-426614174000')
  await panel.getByRole('button', { name: '刷新成本' }).click()
  await expect.poll(() => costRequests).toBe(2)
})

test('非管理员拿到 cost:read 权限后可见成本面板', async ({ page }) => {
  let costRequests = 0
  await page.route('**/api/v1/operations/incidents?*', (route) =>
    route.fulfill({ json: { data: { groups: [] } } }),
  )
  await page.route('**/api/v1/analytics/cost?*', (route) => {
    costRequests += 1
    return route.fulfill({ json: { data: [] } })
  })
  await page.route('**/api/v1/analytics/budget', (route) =>
    route.fulfill({ json: { data: budgetPayload() } }),
  )
  await mockSession(page)
  await page.route('**/api/v1/auth/profile', (route) =>
    route.fulfill({
      json: {
        data: {
          username: 'operator',
          roles: ['ONCALL'],
          menus: [
            {
              id: 'menu-operations',
              parentId: null,
              code: 'operations',
              title: '运营看板',
              path: '#/operations',
              icon: '运',
              menuType: 'MENU',
              permission: 'operations:read',
              sortOrder: 10,
              enabled: true,
              version: 0,
            },
          ],
          permissions: ['operations:read', 'cost:read'],
          services: [],
          environments: [],
        },
      },
    }),
  )
  await page.goto('/#/operations')
  await page.getByLabel('用户名', { exact: true }).fill('operator')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await expect(page.getByRole('heading', { name: '模型成本' })).toBeVisible()
  await expect.poll(() => costRequests).toBe(1)
})

test('非管理员看不到成本面板，也不会请求成本接口', async ({ page }) => {
  let costRequests = 0
  let budgetRequests = 0
  await page.route('**/api/v1/operations/incidents?*', (route) =>
    route.fulfill({ json: { data: { groups: [] } } }),
  )
  await page.route('**/api/v1/analytics/cost?*', (route) => {
    costRequests += 1
    return route.fulfill({ json: { data: [] } })
  })
  await page.route('**/api/v1/analytics/budget', (route) => {
    budgetRequests += 1
    return route.fulfill({ json: { data: budgetPayload() } })
  })
  await mockSession(page)
  // 覆盖默认 profile：值班人员有运营看板菜单，但不是 ADMIN
  await page.route('**/api/v1/auth/profile', (route) =>
    route.fulfill({
      json: {
        data: {
          username: 'operator',
          roles: ['ONCALL'],
          menus: [
            {
              id: 'menu-operations',
              parentId: null,
              code: 'operations',
              title: '运营看板',
              path: '#/operations',
              icon: '运',
              menuType: 'MENU',
              permission: 'operations:read',
              sortOrder: 10,
              enabled: true,
              version: 0,
            },
          ],
          permissions: ['operations:read'],
          services: [],
          environments: [],
        },
      },
    }),
  )
  await page.goto('/#/operations')
  await page.getByLabel('用户名', { exact: true }).fill('operator')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await expect(page.getByRole('heading', { name: '运营看板' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '模型成本' })).toHaveCount(0)
  expect(costRequests).toBe(0)
  expect(budgetRequests).toBe(0)
})

test('诊断成本预算超限时展示阻断提示，事件处置与成本明细不受影响', async ({ page }) => {
  await page.route('**/api/v1/operations/incidents?*', (route) =>
    route.fulfill({ json: { data: { groups: [] } } }),
  )
  await page.route('**/api/v1/analytics/cost?*', (route) =>
    route.fulfill({ json: { data: [] } }),
  )
  await page.route('**/api/v1/analytics/budget', (route) =>
    route.fulfill({
      json: {
        data: budgetPayload({
          enabled: true,
          state: 'EXCEEDED',
          dailyCostLimit: 10,
          warnThreshold: 8,
          usedLast24Hours: 10.5,
          usedPercent: 105,
          remaining: 0,
          pricedReports: 3,
          unpricedReports: 2,
        }),
      },
    }),
  )
  await mockSession(page)
  await page.goto('/#/operations')
  await login(page)
  const panel = page.getByLabel('模型成本面板')
  const budgetPanel = panel.getByLabel('诊断成本预算概览')
  await expect(budgetPanel.getByText('超限', { exact: true })).toBeVisible()
  await expect(budgetPanel).toContainText('AGENT_BUDGET_EXCEEDED')
  await expect(budgetPanel).toContainText('事件处置与已有会话不受影响')
  await expect(budgetPanel).toContainText('10.50 USD')
  await expect(budgetPanel).toContainText('105%')
  await expect(budgetPanel).toContainText('剩余额度')
  await expect(budgetPanel.getByText('0.00 USD', { exact: true })).toBeVisible()
  await expect(budgetPanel).toContainText('2 条（无单价或其他币种）')
  // 预算超限只暂停新建诊断会话，成本明细接口仍正常展示空态
  await expect(panel.getByText('该范围内没有模型调用记录。')).toBeVisible()
})
