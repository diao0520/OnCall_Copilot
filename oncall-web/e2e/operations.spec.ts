import { expect, test } from '@playwright/test'
import { pickOption } from './ui'
import { mockSession } from './auth'

test('运营看板提交筛选并显示样本分母，事件追踪按页查看关联 ID', async ({ page }) => {
  const eventTime = '2026-11-21T02:00:00Z'
  const incident = {
    incidentId: 'ops-incident',
    title: '订单服务恢复记录',
    status: 'CLOSED',
    severity: 'SEV2',
    service: 'order-service',
    environment: 'dev',
    cluster: 'local',
    namespace: 'test',
    alertCount: 1,
    version: 2,
    assigneeId: 'operator',
    firstOccurredAt: eventTime,
    lastObservedAt: eventTime,
  }
  let filters = new URLSearchParams()
  let statsRequests = 0
  await page.route('**/api/v1/**', async (route) => {
    const url = new URL(route.request().url())
    let data: unknown
    if (url.pathname.endsWith('/operations/incidents')) {
      statsRequests++
      filters = url.searchParams
      data = {
        groups: [
          {
            service: 'order-service',
            environment: 'dev',
            incidents: 2,
            active: 1,
            closed: 1,
            acknowledgementSamples: 2,
            mttaSeconds: 12,
            recoverySamples: 1,
            mttrSeconds: 60,
          },
        ],
        deliveries: { deliveries: 5, duplicateDeliveries: 2, alertEvents: 3 },
        definitions: [
          {
            key: 'deliveries',
            label: '告警投递数',
            timeField: 'alert_delivery.received_at',
            definition: '时间窗内收到的全部告警投递行数，包含重复投递。',
            exclusion: '按服务/环境权限过滤；无其他排除。',
            denominator: '不去重，与有效告警数和聚合后事件数分列。',
          },
          {
            key: 'alertEvents',
            label: '有效 Alert Event 数',
            timeField: 'alert_delivery.received_at',
            definition: '时间窗内至少有一条投递的去重告警事件数（COUNT DISTINCT alert_event.id）。',
            exclusion: '按服务/环境权限过滤。',
            denominator: '与告警投递数分列，不把重复投递算作多条告警。',
          },
        ],
      }
    } else if (url.pathname.endsWith('/trace')) {
      const second = url.searchParams.get('page') === '2'
      data = {
        page: second ? 2 : 1,
        more: !second,
        items: [
          {
            kind: second ? 'REQUEST' : 'RECOVERY_OVERRIDE',
            id: second ? 'request-1' : 'override-1',
            parentId: second ? 'delivery-1' : 'order-1',
            status: second ? 'generic-demo' : 'APPROVED',
            occurredAt: eventTime,
          },
        ],
      }
    } else if (url.pathname.endsWith('/timeline') || url.pathname.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (url.pathname.endsWith('/ops-incident')) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await mockSession(page)
  await page.emulateMedia({ colorScheme: 'light' })
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('operator')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('link', { name: '运营看板', exact: true }).first().click()
  await expect(page.getByRole('heading', { name: '运营看板' })).toBeVisible()
  await expect(page.getByRole('cell', { name: '60 秒（1）', exact: true })).toBeVisible()
  const chart = page.locator('.ops-chart__canvas canvas')
  await expect(chart).toBeVisible()
  const countBeforeThemeChange = statsRequests
  const themeButton = page.getByRole('button', { name: '夜间模式', exact: true })
  await themeButton.click()
  await expect(themeButton).toHaveAttribute('aria-pressed', 'true')
  await expect(chart).toBeVisible()
  await expect(page.getByRole('cell', { name: '60 秒（1）', exact: true })).toBeVisible()
  expect(statsRequests).toBe(countBeforeThemeChange)
  await themeButton.click()
  await expect(page.getByLabel('告警流量口径')).toContainText('5')
  await expect(page.getByLabel('告警流量口径')).toContainText('2')
  await expect(page.getByLabel('告警流量口径')).toContainText('3')
  await expect(
    page.getByText('投递量按收到的投递行数计（含重复投递）；有效告警按去重后的 Alert Event 计；聚合后事件按 Incident 首次发生时间计。三者分列，不混算。'),
  ).toBeVisible()
  await page.getByText('指标口径说明', { exact: true }).click()
  await expect(page.getByRole('cell', { name: '告警投递数', exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: '有效 Alert Event 数', exact: true })).toBeVisible()
  await page.getByLabel('服务名').fill('order-service')
  await pickOption(page, '环境', 'dev')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect.poll(() => filters.get('service')).toBe('order-service')
  expect(filters.get('environment')).toBe('dev')

  await page
    .getByRole('link', { name: /事件管理/ })
    .first()
    .click()
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByRole('button', { name: '业务追踪' }).click()
  await expect(dialog.getByText('override-1', { exact: true })).toBeVisible()
  await dialog.getByRole('button', { name: '下一页' }).click()
  await expect(dialog.getByText('request-1', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '上一页' })).toBeVisible()
})
