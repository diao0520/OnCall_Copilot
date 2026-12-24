import { expect, test, type Page } from '@playwright/test'
import { pickOption, toggleCheckbox } from './ui'
import { mockSession } from './auth'
import type { DependencyRule, MaintenanceSilence } from '../src/utils/alert-policy'
import type { Incident, IncidentRelation } from '../src/types'

const at = '2026-11-21T02:00:00Z'
const primary: Incident = {
  incidentId: 'database-incident',
  title: '数据库不可用',
  status: 'OPEN',
  severity: 'SEV2',
  service: 'database',
  environment: 'prod',
  cluster: 'main',
  namespace: null,
  alertCount: 1,
  version: 0,
  assigneeId: null,
  firstOccurredAt: at,
  lastObservedAt: at,
}
const dependent: Incident = {
  ...primary,
  incidentId: 'checkout-incident',
  title: '结账超时',
  service: 'checkout',
}

async function setup(page: Page, admin = true) {
  await page.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    let data: unknown
    if (path.endsWith('/auth/me')) {
      data = {
        username: 'operator',
        roles: admin ? ['ROLE_ADMIN'] : ['ROLE_ONCALL'],
        permissions: [],
      }
    } else if (path.endsWith('/incidents')) {
      data = { items: [dependent, primary], total: 2, page: 1, size: 20 }
    } else if (
      path.endsWith('/admin/permissions') ||
      path.endsWith('/admin/users') ||
      path.endsWith('/admin/roles')
    ) {
      expect(admin).toBe(true)
      data = []
    } else if (path.endsWith('/admin/sources')) {
      data = []
    } else {
      const incident = [dependent, primary].find((row) => path.endsWith('/' + row.incidentId))
      if (incident) data = incident
      else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
        data = { items: [], total: 0, page: 1, size: 20 }
      else throw new Error('未配置的测试请求 ' + path)
    }
    await route.fulfill({ json: { data } })
  })
  await mockSession(page)
}

async function signIn(page: Page) {
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('operator')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: /^登录/ }).click()
}

test('管理员创建依赖规则、更新版本并从版本冲突恢复', async ({ page }) => {
  await setup(page)
  const fields = {
    enabled: true,
    primaryService: 'database',
    primaryAlert: 'DatabaseDown',
    dependentService: 'checkout',
    dependentAlert: 'CheckoutTimeout',
    environment: 'prod',
    cluster: 'main',
    windowSeconds: 180,
    resourceLabel: 'instance',
    notificationKinds: ['INCIDENT_CREATED'],
  }
  let row: DependencyRule | undefined
  await page.route('**/api/v1/admin/dependency-rules', async (route) => {
    const request = route.request()
    expect(request.headers().authorization).toBe('Bearer browser-test-session')
    if (request.method() === 'GET') {
      await route.fulfill({ json: { data: row ? [row] : [] } })
      return
    }
    expect(request.method()).toBe('POST')
    if (!row) {
      expect(request.postDataJSON()).toEqual(fields)
      row = { ...fields, id: 'rule-1', version: 0 }
    } else if (row.version === 0) {
      expect(request.postDataJSON()).toEqual({
        ...fields,
        id: row.id,
        expectedVersion: 0,
        enabled: false,
      })
      row = { ...row, enabled: false, version: 1 }
    } else if (row.version === 1) {
      expect(request.postDataJSON()).toMatchObject({ id: row.id, expectedVersion: 1 })
      row = { ...row, version: 2 }
      await route.fulfill({ status: 409, json: { message: '规则已更新' } })
      return
    } else {
      expect(request.postDataJSON()).toMatchObject({
        id: row.id,
        expectedVersion: 2,
        enabled: true,
      })
      row = { ...row, enabled: true, version: 3 }
    }
    await route.fulfill({ json: { data: row } })
  })

  await signIn(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: '依赖规则', exact: true }).click()
  await expect(page.getByText('暂无依赖规则')).toBeVisible()
  await page.getByLabel('主服务', { exact: true }).fill(fields.primaryService)
  await page.getByLabel('主告警', { exact: true }).fill(fields.primaryAlert)
  await page.getByLabel('依赖服务', { exact: true }).fill(fields.dependentService)
  await page.getByLabel('依赖告警', { exact: true }).fill(fields.dependentAlert)
  await pickOption(page, '环境', fields.environment)
  await page.getByLabel('集群', { exact: true }).fill(fields.cluster)
  await page.getByLabel('时间窗（秒）').fill(String(fields.windowSeconds))
  await page.getByLabel('资源标签').fill(fields.resourceLabel)
  await toggleCheckbox(page, '抑制事件创建通知')

  const save = page.getByRole('button', { name: '保存规则' })
  await save.click()
  await expect(page.getByText('已启用 · 版本 0')).toBeVisible()
  await page.getByRole('button', { name: '编辑规则', exact: true }).click()
  await toggleCheckbox(page, '启用规则', false)
  await save.click()
  await expect(page.getByText('已停用 · 版本 1')).toBeVisible()

  await toggleCheckbox(page, '启用规则')
  await save.click()
  await expect(page.getByRole('alert')).toContainText('请刷新列表')
  await expect(save).toBeDisabled()
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.getByText('已停用 · 版本 2')).toBeVisible()
  await page.getByRole('button', { name: '编辑规则', exact: true }).click()
  await toggleCheckbox(page, '启用规则')
  await save.click()
  await expect(page.getByText('已启用 · 版本 3')).toBeVisible()
})

test.use({ timezoneId: 'UTC' })

test('管理员创建维护静默并提交取消原因与版本', async ({ page }) => {
  await setup(page)
  const fields = {
    service: 'checkout',
    environment: 'prod',
    cluster: 'main',
    reason: '数据库升级',
    startsAt: '2026-11-21T02:00:00.000Z',
    endsAt: '2026-11-21T03:00:00.000Z',
  }
  let row: MaintenanceSilence | undefined
  await page.clock.setFixedTime(new Date('2026-11-21T02:30:00Z'))
  await page.route('**/api/v1/admin/maintenance-silences', async (route) => {
    if (route.request().method() === 'GET') {
      await route.fulfill({ json: { data: row ? [row] : [] } })
      return
    }
    expect(route.request().method()).toBe('POST')
    expect(route.request().postDataJSON()).toEqual(fields)
    row = { ...fields, id: 'silence-1', version: 1, cancelledAt: null }
    await route.fulfill({ json: { data: row } })
  })
  await page.route('**/api/v1/admin/maintenance-silences/silence-1/cancel', async (route) => {
    expect(route.request().method()).toBe('POST')
    expect(route.request().postDataJSON()).toEqual({ reason: '维护提前结束', expectedVersion: 1 })
    row = { ...row!, version: 2, cancelledAt: '2026-11-21T02:30:00Z', cancelReason: '维护提前结束' }
    await route.fulfill({ json: { data: row } })
  })

  await signIn(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: '维护静默', exact: true }).click()
  await expect(page.getByText('暂无维护静默')).toBeVisible()
  await page.getByLabel('服务', { exact: true }).fill(fields.service)
  await pickOption(page, '环境', fields.environment)
  await page.getByLabel('集群', { exact: true }).fill(fields.cluster)
  await page.getByLabel('开始时间（本地时间）').fill('2026-11-21T02:00')
  await page.getByLabel('结束时间（本地时间）').fill('2026-11-21T01:59')
  await page.getByLabel('静默原因', { exact: true }).fill(fields.reason)
  const create = page.getByRole('button', { name: '创建静默', exact: true })
  await create.click()
  await expect(page.getByRole('alert')).toContainText('结束时间必须晚于开始时间')
  await page.getByLabel('结束时间（本地时间）').fill('2026-11-21T03:00')
  await create.click()

  await expect(page.getByText(/静默生效/)).toBeVisible()
  await expect(page.getByText(/全部告警/)).toBeVisible()
  await page.getByRole('button', { name: '取消静默', exact: true }).click()
  const confirm = page.getByRole('button', { name: '确认取消静默' })
  await expect(confirm).toBeDisabled()
  await page.getByLabel('取消原因').fill(' 维护提前结束 ')
  await confirm.click()
  await expect(page.getByText(/已取消 ·/)).toBeVisible()
  await expect(page.getByRole('button', { name: '取消静默', exact: true })).toHaveCount(0)
})

test('值班人员查看疑似主故障两个方向、抑制状态与生效静默', async ({ page }) => {
  await setup(page, false)
  await page.route('**/api/v1/incidents/*/relations?*', async (route) => {
    const onPrimary = route.request().url().includes('/database-incident/')
    const relation: IncidentRelation = {
      relationId: 'relation-1',
      type: 'RELATED',
      otherIncident: onPrimary ? dependent : primary,
      reason: '依赖规则匹配',
      createdBy: 'system',
      createdAt: at,
      unlinkReason: null,
      unlinkedBy: null,
      unlinkedAt: null,
      automatic: {
        primaryIncidentId: primary.incidentId,
        ruleId: 'rule-1',
        ruleVersion: 2,
        deltaMillis: 1500,
        suppressionActive: !onPrimary,
        notificationKinds: ['INCIDENT_CREATED'],
      },
    }
    await route.fulfill({ json: { data: { items: [relation], total: 1, page: 1, size: 20 } } })
  })
  await page.route('**/api/v1/incidents/*/maintenance-silences', async (route) => {
    expect(route.request().method()).toBe('GET')
    const data = route.request().url().includes('/checkout-incident/')
      ? [{ id: 'silence-1', reason: '数据库升级', endsAt: '2026-11-21T03:00:00Z' }]
      : []
    await route.fulfill({ json: { data } })
  })

  await signIn(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await expect(page.getByText(/配置维护需要管理员权限/)).toBeVisible()
  await expect(page.getByRole('button', { name: '依赖规则', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '维护静默', exact: true })).toHaveCount(0)
  await page.getByRole('link', { name: /事件管理/ }).click()
  await page.getByRole('button', { name: dependent.title, exact: true }).click()
  const dialog = page.getByRole('dialog')
  const relations = dialog.getByRole('button', { name: '关联事件', exact: true })
  const silences = dialog.getByRole('button', { name: '维护静默', exact: true })

  await silences.click()
  await expect(dialog.getByText('静默生效', { exact: true })).toBeVisible()
  await expect(dialog.getByText(/数据库升级/)).toBeVisible()
  await relations.click()
  await expect(dialog.getByText(/数据库不可用 → 结账超时/)).toBeVisible()
  await expect(dialog.getByText('通知抑制生效', { exact: true })).toBeVisible()
  await expect(dialog.getByText(/版本 2.*1500 毫秒/)).toBeVisible()
  await dialog.getByRole('button', { name: primary.title, exact: true }).click()

  await relations.click()
  await expect(dialog.getByText(/数据库不可用（当前事件） → 结账超时/)).toBeVisible()
  await expect(dialog.getByText('通知抑制未生效', { exact: true })).toBeVisible()
  await silences.click()
  await expect(dialog.getByText('暂无生效中的维护静默')).toBeVisible()
})
