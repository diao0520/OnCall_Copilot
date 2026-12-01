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
      data = [
        {
          id: 'timeline-1',
          eventType: 'INCIDENT_CREATED',
          summary: '测试告警聚合为事件',
          actorId: 'system',
          occurredAt: '2026-10-29T07:01:00Z',
        },
      ]
    else if (url.pathname.endsWith('/alerts'))
      data = [
        {
          eventId: 'event-1',
          sourceEventId: 'source-event-1',
          status: 'FIRING',
          severity: 'SEV2',
          instance: 'instance-1',
          occurredAt: '2026-10-29T07:00:00Z',
        },
      ]
    else if (url.pathname.endsWith('/' + incident.incidentId)) data = current
    else data = { items: [current], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await expect(page.getByRole('heading', { name: '事件工作台', exact: true })).toBeVisible()
  await page.screenshot({ path: 'test-results/workspace-desktop.png', fullPage: true })
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByText('测试告警聚合为事件')).toBeVisible()
  await page.screenshot({ path: 'test-results/incident-detail.png', fullPage: true })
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
  await page.screenshot({ path: 'test-results/workspace-mobile.png', fullPage: true })
})
