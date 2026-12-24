import { defaultProfile, mockSession } from './auth'
import { test, expect, type Page } from '@playwright/test'
import { pickOption, toggleCheckbox, comboboxInput } from './ui'
const incident = {
  incidentId: 'p0-inc',
  title: 'P0 业务测试事件',
  severity: 'SEV3',
  status: 'OPEN',
  service: 'orders',
  environment: 'prod',
  cluster: 'local',
  namespace: 'default',
  alertCount: 1,
  version: 4,
  assigneeId: null,
  firstOccurredAt: '2026-11-16T01:00:00Z',
  lastObservedAt: '2026-11-16T01:10:00Z',
}
async function setup(page: Page, admin = true) {
  const writes: { path: string; body: Record<string, unknown>; key: string | undefined }[] = []
  const notes: Record<string, unknown>[] = []
  const users = [
    {
      username: 'operator',
      displayName: '值班人员',
      role: 'ONCALL',
      enabled: true,
      services: ['orders'],
      environments: ['prod'],
      version: 2,
      permissions: ['note:write'],
      permissionOverrides: null,
      lockedUntil: '2099-01-01T00:00:00Z',
      failedLoginCount: 5,
    },
  ]
  const sources = [
    {
      code: 'generic-demo',
      displayName: '业务来源',
      enabled: true,
      sourceType: 'GENERIC',
      environment: 'prod',
      cluster: 'local',
      namespace: 'default',
      version: 1,
    },
  ]
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname.replace('/api/v1', '')
    let data: unknown = []
    if (!['GET', 'HEAD'].includes(req.method())) {
      const body = (req.postData() ? req.postDataJSON() : {}) as Record<string, unknown>
      writes.push({ path, body, key: req.headers()['idempotency-key'] })
      if (path.endsWith('/notes')) {
        data = {
          ...body,
          noteId: 'note-' + (notes.length + 1),
          actorId: 'admin',
          createdAt: '2026-11-16T02:00:00Z',
        }
        notes.unshift(data as Record<string, unknown>)
      } else data = { ...body, version: 3 }
    } else if (path === '/auth/me')
      data = {
        username: admin ? 'admin' : 'operator',
        roles: [admin ? 'ROLE_ADMIN' : 'ROLE_ONCALL'],
        permissions: ['note:write', 'incident:write'],
        services: ['orders'],
        environments: ['prod'],
      }
    else if (path === '/incidents') data = { items: [incident], total: 1, page: 1, size: 20 }
    else if (path === '/incidents/p0-inc') data = incident
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/owner'))
      data = { ownerId: 'operator', ownerTeam: '支付团队', severitySource: 'RULE' }
    else if (path.endsWith('/notes'))
      data = { items: notes, total: notes.length, page: 1, size: 20 }
    else if (path === '/admin/permissions')
      data = [
        { id: 'note:write', label: '事件备注' },
        { id: 'ticket:approve', label: '审批工单' },
      ]
    else if (path === '/admin/users') data = users
    else if (path === '/admin/sources') data = sources
    else if (path === '/admin/rules' || path === '/admin/routes') data = []
    return route.fulfill({ json: { code: 'OK', data } })
  })
  await mockSession(page)
  // 普通用户用例的导航视图也要与身份一致：`/auth/profile` 返回 ADMIN 时，
  // 事件页会据 `permission.isAdmin` 去读 `/admin/sources` 填充来源筛选。
  if (!admin) {
    await page.route('**/api/v1/auth/profile', (route) =>
      route.fulfill({
        json: { data: { ...defaultProfile, username: 'operator', roles: ['ONCALL'] } },
      }),
    )
  }
  await page.goto('/')
  await page.locator('input[name=username]').fill(admin ? 'admin' : 'operator')
  await page.locator('input[name=password]').fill('test-password-123')
  await page.locator('form.login-card button').click()
  await expect(page.getByRole('button', { name: incident.title, exact: true })).toBeVisible()
  return writes
}
test('管理员维护用户范围时保留版本并不发送空密码', async ({ page }) => {
  const writes = await setup(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: /值班人员 operator/ }).click()
  await page.getByLabel('服务范围（英文逗号分隔）').fill('orders, billing, orders')
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByText('配置已保存', { exact: true })).toBeVisible()
  expect(writes[0]?.path).toBe('/admin/users/operator')
  expect(writes[0]?.body).toMatchObject({ expectedVersion: 2, services: ['orders', 'billing'] })
  expect(writes[0]?.body).not.toHaveProperty('password')
})
test('普通用户仅显示自己的范围且不读取管理员配置', async ({ page }) => {
  const requests: string[] = []
  page.on('request', (req) => requests.push(new URL(req.url()).pathname))
  await setup(page, false)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await expect(
    page.getByText('当前账号可查看自己的身份与服务范围。配置维护需要管理员权限。'),
  ).toBeVisible()
  await expect(page.getByText(/服务范围：orders；环境：prod/)).toBeVisible()
  expect(requests.some((path) => path.includes('/admin/'))).toBe(false)
})
test('来源协议与规则条件通过表单保存', async ({ page }) => {
  const writes = await setup(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: '告警来源', exact: true }).click()
  await page.getByRole('button', { name: /业务来源 generic-demo/ }).click()
  await pickOption(page, '接入协议', 'SkyWalking')
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByText('配置已保存', { exact: true })).toBeVisible()
  expect(writes[0]?.body).toMatchObject({ expectedVersion: 1, sourceType: 'SKYWALKING' })
  await page.getByRole('button', { name: '基础告警规则', exact: true }).click()
  await page.getByLabel('配置 ID', { exact: true }).fill('orders-rule')
  await page.getByLabel('规则名称').fill('订单升级')
  await comboboxInput(page, '字段').fill('value')
  // el-select 的 allow-create 需要回车才会把输入内容提交为新选项。
  await comboboxInput(page, '字段').press('Enter')
  await pickOption(page, '操作符', 'GTE')
  await page.getByLabel('值', { exact: true }).fill('90')
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByText('配置已保存', { exact: true })).toBeVisible()
  expect(writes[1]?.body).toMatchObject({
    expectedVersion: -1,
    conditions: [{ field: 'value', operator: 'GTE', value: '90' }],
    stopOnMatch: true,
  })
})
test('独立备注追加更正保留原文，升级携带当前版本与幂等键', async ({ page }) => {
  const writes = await setup(page)
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  await page.getByRole('button', { name: '负责人 / 升级 / 备注' }).click()
  await expect(page.getByText(/Owner：operator/)).toBeVisible()
  await page.getByLabel('备注正文').fill('检查了连接池')
  await page.getByRole('button', { name: '保存备注', exact: true }).click()
  await expect(page.getByText('检查了连接池', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '追加更正', exact: true }).click()
  await page.getByLabel('备注正文').fill('检查连接池与慢查询')
  await page.getByLabel('更正原因').fill('补充排查范围')
  await page.getByRole('button', { name: '保存备注', exact: true }).click()
  await expect(page.getByText('检查了连接池', { exact: true })).toBeVisible()
  await expect(page.getByText('检查连接池与慢查询', { exact: true })).toBeVisible()
  expect(writes[1]?.body).toMatchObject({ correctionOf: 'note-1', reason: '补充排查范围' })
  await pickOption(page, '目标严重程度', 'SEV1')
  await page.getByLabel('升级原因').fill('用户无法下单')
  await page.getByRole('button', { name: '升级并通知' }).click()
  await expect(page.getByText('事件已升级，通知已加入发送队列。')).toBeVisible()
  expect(writes[2]?.body).toMatchObject({
    severity: 'SEV1',
    expectedVersion: 4,
    reason: '用户无法下单',
  })
  expect(writes.every((write) => write.key)).toBe(true)
})
test('管理员权限撤回后清空管理数据与编辑表单', async ({ page }) => {
  await setup(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: /值班人员 operator/ }).click()
  await page.route('**/api/v1/admin/users/operator', (route) =>
    route.fulfill({ status: 403, json: { code: 'FORBIDDEN', message: '管理权限已撤回' } }),
  )
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('管理权限已撤回')
  await expect(page.getByRole('button', { name: /值班人员 operator/ })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '保存配置', exact: true })).toHaveCount(0)
})
test('工单处置历史可查看多次提交的完整正文', async ({ page }) => {
  await setup(page)
  await page.route('**/api/v1/ticket-capabilities', (route) =>
    route.fulfill({
      json: {
        data: {
          canRequest: true,
          canApprove: true,
          canExecute: true,
          canAssign: true,
          services: ['orders'],
          environments: ['prod'],
          assignees: ['operator'],
        },
      },
    }),
  )
  const order = {
    workOrderId: 'w1',
    incidentId: 'p0-inc',
    orderNo: 'WO-1',
    title: '排查订单',
    assigneeId: 'operator',
    status: 'WAITING_VERIFY',
    version: 5,
    allowedActions: [],
    solutionProposal: '排查连接池',
  }
  await page.route('**/api/v1/work-orders**', (route) => {
    const url = new URL(route.request().url())
    const data = url.pathname.endsWith('/dispositions')
      ? {
          items: [
            {
              dispositionId: 'd1',
              workOrderVersion: 3,
              actualActions: '首次处置正文',
              actionResult: '未完全恢复',
              evidence: '首次证据',
              performedAt: '2026-11-16T01:00:00Z',
              actorId: 'operator',
              reason: '第一次提交',
              createdAt: '2026-11-16T01:01:00Z',
            },
            {
              dispositionId: 'd2',
              workOrderVersion: 5,
              actualActions: '第二次处置正文',
              actionResult: '服务恢复',
              evidence: '第二次证据',
              performedAt: '2026-11-16T02:00:00Z',
              actorId: 'operator',
              reason: '再次提交',
              createdAt: '2026-11-16T02:01:00Z',
            },
          ],
          total: 2,
          page: 1,
          size: 20,
        }
      : url.pathname.endsWith('/history')
        ? []
        : url.pathname.endsWith('/w1')
          ? order
          : [order]
    return route.fulfill({ json: { data } })
  })
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  await page.getByRole('button', { name: '审批与工单', exact: true }).click()
  await page.getByRole('button', { name: /排查订单 WO-1/ }).click()
  await page.getByRole('button', { name: '查看处置版本', exact: true }).click()
  await expect(page.getByText('首次处置正文', { exact: true })).toBeVisible()
  await expect(page.getByText('第二次处置正文', { exact: true })).toBeVisible()
  await expect(page.getByText('首次证据', { exact: true })).toBeVisible()
  await expect(page.getByText('第二次证据', { exact: true })).toBeVisible()
})

test('账号支持自定义权限、显式只读和角色默认权限', async ({ page }) => {
  const writes = await setup(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: /值班人员 operator/ }).click()
  await toggleCheckbox(page, '自定义操作权限')
  await expect(page.getByLabel('事件备注（note:write）', { exact: true })).toBeChecked()
  await toggleCheckbox(page, '审批工单（ticket:approve）')
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByText('配置已保存', { exact: true })).toBeVisible()
  expect(writes[0]?.body.permissions).toEqual(['note:write', 'ticket:approve'])
  await page.getByRole('button', { name: /值班人员 operator/ }).click()
  await pickOption(page, '角色', '只读用户')
  await toggleCheckbox(page, '自定义操作权限')
  await toggleCheckbox(page, '事件备注（note:write）', false)
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByText('配置已保存', { exact: true })).toBeVisible()
  expect(writes[1]?.body).toMatchObject({ role: 'VIEWER', permissions: [] })
  await page.getByRole('button', { name: /值班人员 operator/ }).click()
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByText('配置已保存', { exact: true })).toBeVisible()
  expect(writes[2]?.body.permissions).toBeNull()
})

test('Owner 路由保存服务、环境和负责人并携带创建版本', async ({ page }) => {
  const writes = await setup(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: 'Owner 路由', exact: true }).click()
  await page.getByLabel('配置 ID', { exact: true }).fill('orders-owner')
  await page.getByLabel('服务', { exact: true }).fill('orders')
  await pickOption(page, '环境', 'prod')
  await page.getByLabel('Owner 用户名', { exact: true }).fill('operator')
  await page.getByLabel('Owner 团队', { exact: true }).fill('支付团队')
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByText('配置已保存', { exact: true })).toBeVisible()
  expect(writes[0]).toMatchObject({
    path: '/admin/routes/orders-owner',
    body: {
      expectedVersion: 0,
      service: 'orders',
      environment: 'prod',
      ownerId: 'operator',
      ownerTeam: '支付团队',
      enabled: true,
    },
  })
})

test('管理员可撤销已选账号全部会话', async ({ page }) => {
  const writes = await setup(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: /值班人员 operator/ }).click()
  await page.getByRole('button', { name: '撤销该账号全部会话', exact: true }).click()
  await expect(page.getByText('该账号的全部会话已撤销', { exact: true })).toBeVisible()
  expect(writes[0]?.path).toBe('/auth/users/operator/revoke')
})

test('只读账号保留备注与 Owner 信息但不展示写入入口', async ({ page }) => {
  await setup(page, false)
  await page.route('**/api/v1/auth/me', (route) =>
    route.fulfill({
      json: {
        data: {
          username: 'operator',
          roles: ['ROLE_VIEWER'],
          permissions: [],
          services: ['orders'],
          environments: ['prod'],
        },
      },
    }),
  )
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  await page.getByRole('button', { name: '负责人 / 升级 / 备注' }).click()
  await expect(page.getByText(/Owner：operator/)).toBeVisible()
  await expect(page.getByLabel('备注内容', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '升级并通知' })).toHaveCount(0)
  await expect(page.getByText('暂无独立备注')).toBeVisible()
})

test('管理员解锁账号携带当前用户版本', async ({ page }) => {
  const writes = await setup(page)
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: /值班人员 operator/ }).click()
  await page.getByRole('button', { name: '解锁账号', exact: true }).click()
  await expect(page.getByText('账号已解锁', { exact: true })).toBeVisible()
  expect(writes[0]).toMatchObject({
    path: '/auth/users/operator/unlock',
    body: { expectedVersion: 2 },
  })
})
