import { expect, test } from '@playwright/test'
import type { Page } from '@playwright/test'
import { pickOption, toggleCheckbox } from './ui'
import { mockSession } from './auth'

async function login(page: Page) {
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
}

test('深链接经登录打开事件页，后退与前进恢复标签', async ({ page }) => {
  const incident = {
    incidentId: 'incident-deep-link',
    title: '待查看事件',
    severity: 'SEV2',
    status: 'OPEN',
    service: 'payments',
    environment: 'prod',
    cluster: 'cluster',
    alertCount: 1,
    version: 0,
    firstOccurredAt: '2026-10-29T07:00:00Z',
    lastObservedAt: '2026-10-29T07:01:00Z',
  }
  await page.route('**/api/v1/incidents**', (route) => {
    const url = new URL(route.request().url())
    let data: unknown
    if (url.pathname.endsWith('/incidents')) {
      expect(url.searchParams.get('service')).toBe('payments')
      data = { items: [incident], total: 1, page: 1, size: 20 }
    } else if (url.pathname.endsWith('/' + incident.incidentId)) data = incident
    else if (url.pathname.endsWith('/timeline') || url.pathname.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else data = []
    return route.fulfill({ json: { data } })
  })
  await mockSession(page)
  await page.goto('/#/incidents/incident-deep-link/alerts?service=payments')
  await login(page)
  const alerts = page.getByRole('button', { name: /关联告警/ })
  const timeline = page.getByRole('button', { name: /活动时间线/ })
  await expect(alerts).toHaveAttribute('aria-pressed', 'true')
  await timeline.click()
  await expect(page).toHaveURL(/#\/incidents\/incident-deep-link\?service=payments$/)
  await page.goBack()
  await expect(alerts).toHaveAttribute('aria-pressed', 'true')
  await page.goForward()
  await expect(timeline).toHaveAttribute('aria-pressed', 'true')
  await page.reload()
  await login(page)
  await expect(timeline).toHaveAttribute('aria-pressed', 'true')
  expect(page.url()).not.toContain('browser-test-session')
})

test('可靠性重放要求确认原因并使用路由对应的后端接口', async ({ page }) => {
  let replayed = false
  await page.route('**/api/v1/incidents?*', (route) =>
    route.fulfill({ json: { data: { items: [], total: 0, page: 1, size: 20 } } }),
  )
  await page.route('**/api/v1/admin/outbox', (route) =>
    route.fulfill({
      json: {
        data: [
          {
            id: 'outbox-row',
            eventId: 'alert-event-123',
            status: replayed ? 'PENDING' : 'DLQ',
            attempts: 3,
          },
        ],
      },
    }),
  )
  await page.route('**/api/v1/admin/outbox/outbox-row/replay', (route) => {
    expect(route.request().method()).toBe('POST')
    expect(route.request().headers()['x-oncall-client']).toBe('web')
    expect(route.request().postDataJSON()).toEqual({ reason: '人工核对后补发' })
    replayed = true
    return route.fulfill({ json: { data: null } })
  })
  await mockSession(page)
  await page.goto('/#/reliability')
  await login(page)
  await expect(page.getByRole('heading', { name: '消息可靠性' })).toBeVisible()
  await page.getByRole('button', { name: '处理 alert-event-123' }).click()
  await expect(page.getByRole('heading', { name: '预览消息重放' })).toBeVisible()
  await expect(page.getByRole('button', { name: '确认提交' })).toBeDisabled()
  await page.getByLabel('处理原因').fill('人工核对后补发')
  await page.getByRole('button', { name: '确认提交' }).click()
  await expect(page.getByRole('status').filter({ hasText: '消息重放已安排' })).toBeVisible()
  await expect(page.getByRole('cell', { name: 'PENDING' })).toBeVisible()
  expect(replayed).toBe(true)
})

test('无可靠性权限的用户看不到记录或操作', async ({ page }) => {
  await page.route('**/api/v1/incidents?*', (route) =>
    route.fulfill({ json: { data: { items: [], total: 0, page: 1, size: 20 } } }),
  )
  await page.route('**/api/v1/admin/outbox', (route) =>
    route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } }),
  )
  await mockSession(page)
  await page.goto('/#/reliability')
  await login(page)
  await expect(page.getByRole('alert')).toContainText('当前账户没有该操作权限')
  await expect(page.getByRole('table')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '确认提交' })).toHaveCount(0)
})

test('总览的严重级别和等待数据来自服务端，按当前范围打开我的工单', async ({ page }) => {
  await page.route('**/api/v1/incidents?*', (route) =>
    route.fulfill({ json: { data: { items: [], total: 0, page: 1, size: 20 } } }),
  )
  await page.route('**/api/v1/operations/incidents?*', (route) =>
    route.fulfill({
      json: {
        data: {
          groups: [
            {
              service: 'payment',
              environment: 'prod',
              incidents: 7,
              active: 5,
              closed: 2,
              activeSev1: 2,
              activeSev2: 3,
              unacknowledged: 2,
              oldestUnacknowledgedAt: new Date(Date.now() - 60000).toISOString(),
              acknowledgementSamples: 2,
              mttaSeconds: 10,
              recoverySamples: 2,
              mttrSeconds: 70,
            },
          ],
        },
      },
    }),
  )
  await page.route('**/api/v1/work-orders/queue?*', (route) => {
    const query = new URL(route.request().url()).searchParams
    expect(query.get('mine')).toBe('true')
    expect(query.get('service')).toBe('payment')
    expect(query.get('environment')).toBe('prod')
    return route.fulfill({
      json: {
        data: {
          total: 1,
          items: [
            {
              workOrderId: 'work-order-1',
              incidentId: 'incident-1',
              title: '支付恢复',
              orderNo: 'WO-1',
              service: 'payment',
              environment: 'prod',
              status: 'WAITING_VERIFY',
              assigneeId: 'admin',
              createdAt: '2026-01-01T00:00:00Z',
            },
          ],
        },
      },
    })
  })
  await mockSession(page)
  await page.goto('/#/dashboard')
  await login(page)
  await page.getByLabel('服务名').fill('payment')
  await pickOption(page, '环境', 'prod')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.locator('.stat').filter({ hasText: '活跃 SEV1' })).toContainText('2')
  await expect(page.locator('.stat').filter({ hasText: '活跃 SEV2' })).toContainText('3')
  await expect(page.locator('.stat').filter({ hasText: '尚未认领' })).toContainText(/最久 .*秒/)
  await page.getByRole('link', { name: '我的工单' }).click()
  await expect(page.getByRole('heading', { name: '工单列表' })).toBeVisible()
  await expect(page.getByRole('link', { name: '支付恢复' })).toHaveAttribute(
    'href',
    '#/incidents/incident-1/tickets?workOrder=work-order-1',
  )
})

test('通知通道暂停需明确确认，保存时带版本和原因', async ({ page }) => {
  await page.route('**/api/v1/incidents?*', (route) =>
    route.fulfill({ json: { data: { items: [], total: 0, page: 1, size: 20 } } }),
  )
  await page.route('**/api/v1/auth/me', (route) =>
    route.fulfill({ json: { data: { username: 'admin', roles: ['ROLE_ADMIN'] } } }),
  )
  await page.route('**/api/v1/admin/permissions', (route) => route.fulfill({ json: { data: [] } }))
  let paused = false
  await page.route('**/api/v1/admin/notification-channels/wecom', (route) => {
    if (route.request().method() === 'PUT') {
      expect(route.request().postDataJSON()).toEqual({
        paused: true,
        expectedVersion: 8,
        reason: '测试暂停',
      })
      expect(route.request().headers()['x-oncall-client']).toBe('web')
      paused = true
    }
    return route.fulfill({
      json: { data: { runtimeEnabled: true, paused, version: paused ? 9 : 8 } },
    })
  })
  await mockSession(page)
  await page.goto('/#/management/notification-channels')
  await login(page)
  await expect(page.getByRole('heading', { name: '企业微信通知通道' })).toBeVisible()
  await page.getByRole('button', { name: '暂停通知' }).click()
  await expect(page.getByText(/已经认领的发送可能继续/)).toBeVisible()
  await page.getByLabel('变更原因').fill('测试暂停')
  const save = page.getByRole('button', { name: '保存通道控制' })
  await expect(save).toBeDisabled()
  await toggleCheckbox(page, '我已核对变更影响')
  await save.click()
  await expect(page.getByText('已暂停', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '恢复通知' })).toBeVisible()
})
