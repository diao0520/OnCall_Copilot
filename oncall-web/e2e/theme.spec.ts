import { expect, test, type Locator, type Page } from '@playwright/test'
import { mockSession } from './auth'
import { selectBox } from './ui'

const preferenceKey = 'oncall-theme'
const mockPassword = 'theme-e2e-mock-password'
const incident = {
  incidentId: 'incident-theme-test',
  title: '订单服务连接池异常',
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
const timelineSummary = '连接池告警已聚合到事件'

async function mockWorkspace(page: Page): Promise<void> {
  await page.route('**/api/v1/incidents?*', (route) =>
    route.fulfill({ json: { data: { items: [incident], total: 1, page: 1, size: 20 } } }),
  )
  await page.route(`**/api/v1/incidents/${incident.incidentId}`, (route) =>
    route.fulfill({ json: { data: incident } }),
  )
  await page.route(`**/api/v1/incidents/${incident.incidentId}/timeline?*`, (route) =>
    route.fulfill({
      json: {
        data: {
          items: [
            {
              id: 'timeline-theme-test',
              eventType: 'INCIDENT_CREATED',
              summary: timelineSummary,
              actorId: 'system',
              occurredAt: incident.firstOccurredAt,
            },
          ],
          total: 1,
          page: 1,
          size: 20,
        },
      },
    }),
  )
  await page.route('**/api/v1/admin/sources', (route) => route.fulfill({ json: { data: [] } }))
  await mockSession(page)
}

const themeButton = (page: Page) => page.getByRole('button', { name: '夜间模式', exact: true })
const loginHeading = (page: Page) => page.getByRole('heading', { name: '进入值班工作台' })
const workspaceHeading = (page: Page) =>
  page.getByRole('heading', { name: '事件工作台', exact: true })

async function expectBrand(page: Page): Promise<void> {
  const logo = page.getByRole('img', { name: 'OnCall Copilot', exact: true }).locator('img')
  await expect(logo).toBeVisible()
  await expect.poll(() => logo.evaluate((image: HTMLImageElement) => image.naturalWidth)).toBeGreaterThan(0)
  const favicon = page.locator('link[rel="icon"]')
  expect(await favicon.evaluate((link: HTMLLinkElement) => link.href)).toBe(
    await logo.evaluate((image: HTMLImageElement) => image.currentSrc),
  )
}

async function expectTheme(page: Page, mode: 'dark' | 'light'): Promise<void> {
  const darkClass = /(^|\s)dark(\s|$)/
  const root = page.locator('html')
  if (mode === 'dark') await expect(root).toHaveClass(darkClass)
  else await expect(root).not.toHaveClass(darkClass)
  await expect(themeButton(page)).toHaveAttribute('aria-pressed', String(mode === 'dark'))
}

async function expectSavedPreference(page: Page, mode: 'dark' | 'light'): Promise<void> {
  await expect.poll(() => page.evaluate((key) => localStorage.getItem(key), preferenceKey)).toBe(mode)
}

async function login(page: Page): Promise<void> {
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill(mockPassword)
  await page.getByRole('button', { name: '登录工作台' }).click()
  await expect(workspaceHeading(page)).toBeVisible()
}

/** 读取 CSS 颜色的相对亮度；不依赖截图像素或具体色值。 */
async function luminance(locator: Locator, property: 'color' | 'backgroundColor'): Promise<number> {
  return locator.evaluate((element, property) => {
    const context = document.createElement('canvas').getContext('2d')!
    context.fillStyle = getComputedStyle(element)[property]
    context.fillRect(0, 0, 1, 1)
    const [r, g, b, a] = context.getImageData(0, 0, 1, 1).data
    if (a === 0) throw new Error(`必须检查实际绘制的颜色：${property}`)
    const linear = (byte: number) => {
      const value = byte / 255
      return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4
    }
    return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
  }, property)
}

async function expectReadableDarkSurface(text: Locator, surface: Locator): Promise<void> {
  await expect(text).toBeVisible()
  const background = await luminance(surface, 'backgroundColor')
  const foreground = await luminance(text, 'color')
  expect(background, '背景应明显偏暗').toBeLessThan(0.18)
  expect((foreground + 0.05) / (background + 0.05), '深色背景与文字的对比度').toBeGreaterThanOrEqual(4.5)
}

test('登录页与工作台共享主题偏好，刷新保留主题而不保留会话', async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 900 })
  await page.emulateMedia({ colorScheme: 'light' })
  await mockWorkspace(page)
  await page.goto('/')
  await expect(loginHeading(page)).toBeVisible()
  await expectTheme(page, 'light')
  await expectBrand(page)
  await expect(page.getByLabel('密码', { exact: true })).toHaveValue('')
  await expect(page.locator('#nprogress')).toHaveCount(0)
  await page.screenshot({ path: 'test-results/login-neutral.png', animations: 'disabled' })

  await themeButton(page).click()
  await expectTheme(page, 'dark')
  await expectSavedPreference(page, 'dark')
  await page.reload()
  await expect(loginHeading(page)).toBeVisible()
  await expectTheme(page, 'dark')
  await expectReadableDarkSurface(loginHeading(page), page.locator('.login-card'))

  await login(page)
  await expectTheme(page, 'dark')
  await expectBrand(page)
  await page.getByRole('button', { name: '收起侧边栏' }).click()
  await expectBrand(page)
  await page.getByRole('button', { name: '展开侧边栏' }).click()
  const results = page.locator('.incident-results')
  const incidentTitle = results.getByRole('button', { name: incident.title, exact: true })
  await expect(incidentTitle).toBeVisible()
  await expect(results.getByRole('cell', { name: 'SEV2', exact: true })).toBeVisible()
  const tableHeader = results.getByRole('columnheader', { name: '严重程度', exact: true })
  await expectReadableDarkSurface(tableHeader, tableHeader)
  await expect(page.locator('#nprogress')).toHaveCount(0)
  await page.screenshot({ path: 'test-results/admin-dark.png', animations: 'disabled' })

  await selectBox(page, '事件状态').click()
  const statusOption = page.getByRole('option', { name: '待认领', exact: true })
  const statusPopup = page.locator('.el-select__popper:visible').filter({ has: statusOption })
  await expectReadableDarkSurface(statusOption, statusPopup)
  await workspaceHeading(page).click()
  await expect(statusOption).toBeHidden()

  await incidentTitle.click()
  const details = page.getByRole('dialog', { name: '事件详情' })
  await expectReadableDarkSurface(
    details.getByRole('heading', { name: incident.title }),
    details.locator('.drawer-shell'),
  )
  await expect(details.getByText(timelineSummary, { exact: true })).toBeVisible()
  await page.screenshot({ path: 'test-results/incident-dark.png', animations: 'disabled' })
  await details.getByRole('button', { name: '关闭详情' }).click()
  await expect(details).not.toBeVisible()

  await themeButton(page).click()
  await expectTheme(page, 'light')
  await expectSavedPreference(page, 'light')
  await expect(incidentTitle).toBeVisible()
  expect(await luminance(tableHeader, 'backgroundColor')).toBeGreaterThan(0.65)
  await expect(page.locator('#nprogress')).toHaveCount(0)
  await page.screenshot({ path: 'test-results/admin-light.png', animations: 'disabled' })

  const stored = await page.evaluate(() => JSON.stringify(Object.entries(localStorage)))
  expect(stored).not.toContain('browser-test-session')
  expect(stored).not.toContain(mockPassword)
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.reload()
  await expect(loginHeading(page)).toBeVisible()
  await expect(page.getByLabel('密码', { exact: true })).toHaveValue('')
  await expectTheme(page, 'light')
  await expectSavedPreference(page, 'light')
})

test('首次访问采用系统深色偏好', async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.goto('/#/login')
  await expect(loginHeading(page)).toBeVisible()
  await expectTheme(page, 'dark')
  await page.emulateMedia({ colorScheme: 'light' })
  await expectTheme(page, 'light')
  expect(await page.evaluate((key) => localStorage.getItem(key), preferenceKey)).toBeNull()
})

test('320px 下切换工作台主题不撑宽页面或导航', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 740 })
  await page.emulateMedia({ colorScheme: 'light' })
  await mockWorkspace(page)
  await page.goto('/')
  await login(page)
  const nav = page.getByRole('navigation', { name: '工作台导航', exact: true })
  await expect(nav.getByRole('link', { name: '事件管理', exact: true })).toHaveAttribute('aria-current', 'page')

  for (const mode of ['light', 'dark'] as const) {
    if (mode === 'dark') await themeButton(page).click()
    await expectTheme(page, mode)
    await expect(themeButton(page)).toBeInViewport({ ratio: 1 })
    await expect(nav.getByRole('link', { name: '总览', exact: true })).toBeVisible()
    expect(await nav.evaluate((element) => element.scrollWidth)).toBeLessThanOrEqual(320)
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
  }
  await page.screenshot({ path: 'test-results/admin-mobile-dark.png', animations: 'disabled' })
})
