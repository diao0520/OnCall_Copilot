import { mockSession } from './auth'
import { test, expect } from '@playwright/test'
const incident = {
  incidentId: 'incident-browser-test',
  title: '测试连接池异常',
  severity: 'SEV2',
  status: 'OPEN',
  service: 'order-service',
  environment: 'prod',
  cluster: 'test-cluster',
  namespace: 'production',
  alertCount: 3,
  version: 1,
  assigneeId: null,
  firstOccurredAt: '2026-10-29T07:00:00Z',
  lastObservedAt: '2026-10-29T07:01:00Z',
}
test('login, inspect evidence, acknowledge with a reason and sign out', async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 900 })
  let current = { ...incident }
  let transition: unknown
  await page.route('**/api/v1/**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    expect(request.headers()['authorization']).toBe('Bearer browser-test-session')
    let data: unknown
    if (url.pathname.endsWith('/transitions')) {
      transition = request.postDataJSON()
      current = { ...current, status: 'ACKNOWLEDGED', version: 2 }
      data = current
    } else if (url.pathname.endsWith('/timeline'))
      data = {
        items: [
          {
            id: 'timeline-1',
            eventType: 'INCIDENT_CREATED',
            summary: '测试告警聚合为事件',
            actorId: 'system',
            occurredAt: '2026-10-29T07:01:00Z',
          },
        ],
        total: 1,
        page: 1,
        size: 20,
      }
    else if (url.pathname.endsWith('/alerts'))
      data = {
        items: [
          {
            eventId: 'event-1',
            sourceEventId: 'source-event-1',
            status: 'FIRING',
            severity: 'SEV2',
            instance: 'instance-1',
            occurredAt: '2026-10-29T07:00:00Z',
          },
        ],
        total: 1,
        page: 1,
        size: 20,
      }
    else if (url.pathname.endsWith('/' + incident.incidentId)) data = current
    else data = { items: [current], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await mockSession(page)
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '进入值班工作台' })).toBeVisible()
  await expect(page.locator('#nprogress')).toHaveCount(0)
  await page.screenshot({ path: 'test-results/login-desktop.png', animations: 'disabled' })
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await expect(page.getByRole('heading', { name: '事件工作台', exact: true })).toBeVisible()
  const eventTitle = page.getByRole('button', { name: incident.title, exact: true })
  await expect(eventTitle).toBeVisible()
  await expect(page.getByRole('cell', { name: 'SEV2', exact: true })).toBeVisible()
  await page.screenshot({ path: 'test-results/workspace-desktop.png', fullPage: true, animations: 'disabled' })
  await eventTitle.click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByText('测试告警聚合为事件')).toBeVisible()
  await page.screenshot({ path: 'test-results/incident-detail.png', animations: 'disabled' })
  await dialog.getByRole('button', { name: '关联告警' }).click()
  await expect(dialog.getByText('source-event-1')).toBeVisible()
  await dialog.getByLabel('处理说明').fill('值班人员已接手排查')
  await dialog.getByRole('button', { name: '确认并认领', exact: true }).click()
  await expect(dialog.getByText('确认并认领成功')).toBeVisible()
  expect(transition).toEqual({
    action: 'ACKNOWLEDGE',
    expectedVersion: 1,
    reason: '值班人员已接手排查',
  })
  await page.keyboard.press('Escape')
  await expect(dialog).not.toBeVisible()
  await page.getByRole('button', { name: '退出', exact: true }).click()
  await expect(page.getByRole('heading', { name: '进入值班工作台' })).toBeVisible()
})

test('详情摘要不等待选中标签，历史分页数据按需加载且可独立重试', async ({ page }) => {
  const base = `**/api/v1/incidents/${incident.incidentId}`
  const emptyPage = { items: [], total: 0, page: 1, size: 20 }
  let timelineRequests = 0
  let alertRequests = 0
  let releaseAlerts!: () => void
  const pendingAlerts = new Promise<void>((resolve) => {
    releaseAlerts = resolve
  })

  await page.route('**/api/v1/incidents?*', (route) =>
    route.fulfill({ json: { data: emptyPage } }),
  )
  await page.route('**/api/v1/admin/sources', (route) => route.fulfill({ json: { data: [] } }))
  await page.route(base, (route) => route.fulfill({ json: { data: incident } }))
  await page.route(`${base}/timeline?*`, (route) => {
    timelineRequests++
    return route.fulfill({ json: { data: emptyPage } })
  })
  await page.route(`${base}/alerts?*`, async (route) => {
    if (++alertRequests === 1) {
      await pendingAlerts
      return route.fulfill({ status: 503, json: { code: 'UNAVAILABLE' } })
    }
    return route.fulfill({ json: { data: emptyPage } })
  })

  await mockSession(page)
  const dialog = page.getByRole('dialog')
  try {
    await page.goto(`/#/incidents/${incident.incidentId}/alerts`)
    await page.getByLabel('用户名', { exact: true }).fill('admin')
    await page.getByLabel('密码', { exact: true }).fill('pass')
    await page.getByRole('button', { name: '登录工作台' }).click()
    await expect.poll(() => alertRequests).toBe(1)
    await expect(dialog.getByRole('heading', { name: incident.title })).toBeVisible()
    expect(timelineRequests).toBe(0)
  } finally {
    releaseAlerts()
  }

  await expect(dialog.getByText(/关联告警加载失败/)).toBeVisible()
  await dialog.getByRole('button', { name: '重试' }).click()
  await expect(dialog.getByText('暂无关联告警')).toBeVisible()
  await dialog.getByRole('button', { name: /活动时间线/ }).click()
  await expect(dialog.getByText('暂无活动记录')).toBeVisible()
  await dialog.getByRole('button', { name: /关联告警/ }).click()
  await expect(dialog.getByText('暂无关联告警')).toBeVisible()
  expect(timelineRequests).toBe(1)
  expect(alertRequests).toBe(2)
})

test('an empty backend shows an honest empty state', async ({ page }) => {
  await page.route('**/api/v1/**', (route) =>
    route.fulfill({ json: { code: 'OK', data: { items: [], total: 0, page: 1, size: 20 } } }),
  )
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await expect(page.getByText('暂无符合条件的事件')).toBeVisible()
  await expect(page.getByRole('button', { name: '下一页' })).toBeDisabled()
})

test('mobile workspace stays within the viewport', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.route('**/api/v1/**', (route) =>
    route.fulfill({ json: { code: 'OK', data: { items: [], total: 0, page: 1, size: 20 } } }),
  )
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await expect(page.getByText('暂无符合条件的事件')).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
})

test('窄屏事件卡片保留关键字段，详情面板无需横向滚动', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const item = {
    ...incident,
    title: '生产环境订单服务连接池持续耗尽，待值班人员排查',
    service: 'production-order-fulfillment-service',
    assigneeId: 'oncall-production-platform-team',
  }
  await page.route('**/api/v1/incidents?*', (route) =>
    route.fulfill({ json: { data: { items: [item], total: 1, page: 1, size: 20 } } }),
  )
  await page.route(`**/api/v1/incidents/${item.incidentId}`, (route) =>
    route.fulfill({ json: { data: item } }),
  )
  await page.route(`**/api/v1/incidents/${item.incidentId}/*?*`, (route) =>
    route.fulfill({ json: { data: { items: [], total: 0, page: 1, size: 20 } } }),
  )
  await page.route('**/api/v1/admin/sources', (route) => route.fulfill({ json: { data: [] } }))
  await mockSession(page)
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '进入值班工作台' })).toBeVisible()
  await expect(page.locator('#nprogress')).toHaveCount(0)
  await page.screenshot({ path: 'test-results/login-mobile.png', animations: 'disabled' })
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()

  const nav = page.getByRole('navigation', { name: '工作台导航', exact: true })
  await expect(nav.getByRole('link', { name: '事件管理' })).toHaveAttribute('aria-current', 'page')
  const card = page.getByRole('list', { name: '事件列表' }).getByRole('listitem')
  await expect(card.getByText('SEV2', { exact: true })).toBeVisible()
  await expect(card.getByText(item.service, { exact: false })).toBeVisible()
  await expect(card.getByText(item.assigneeId, { exact: true })).toBeVisible()
  await expect(card.getByText('最近观测', { exact: true })).toBeVisible()
  await page.screenshot({ path: 'test-results/workspace-mobile.png', fullPage: true, animations: 'disabled' })

  const serviceFilter = page.getByLabel('所属服务', { exact: true })
  const filterToggle = page.getByRole('button', { name: /筛选条件|收起筛选/ })
  await expect(serviceFilter).toBeHidden()
  await filterToggle.click()
  await expect(filterToggle).toHaveAttribute('aria-expanded', 'true')
  await serviceFilter.fill('production')
  await page.getByRole('button', { name: '筛选事件' }).click()
  await expect(page).toHaveURL(/service=production/)
  await filterToggle.click()
  await expect(filterToggle).toHaveText('筛选条件 · 1')
  await expect(serviceFilter).toBeHidden()

  await page.setViewportSize({ width: 320, height: 740 })
  const title = card.getByRole('button', { name: item.title })
  await title.press('Enter')
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('heading', { name: item.title })).toBeVisible()
  const tabs = dialog.getByRole('navigation', { name: '事件详情面板' })
  await expect(tabs.getByRole('button')).toHaveCount(10)
  await expect(tabs.getByRole('button', { name: '活动时间线' })).toHaveAttribute('aria-pressed', 'true')
  await tabs.getByRole('button', { name: '关联告警', exact: true }).press('Enter')
  await expect(dialog.getByText('暂无关联告警')).toBeVisible()
  for (const element of [dialog, tabs]) {
    expect(await element.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true)
  }
  await dialog.getByRole('button', { name: '关闭详情' }).click()
  await expect(dialog).not.toBeVisible()
  await expect(title).toBeFocused()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
})
