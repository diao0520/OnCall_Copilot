import { expect, test, type Locator, type Page } from '@playwright/test'
import { mockSession } from './auth'

/**
 * RBAC 管理面板（角色 / 菜单与权限）的端到端用例。
 *
 * 覆盖三件事：
 * 1. 角色页把「菜单节点」勾选结果整理成 `menuIds` 提交，并自动补齐父级页面菜单；
 * 2. 内置角色的编码只读且不可删除，自定义角色可以新建与删除；
 * 3. 菜单页区分页面（MENU）与按钮（BUTTON）两类节点，按钮必须挂在页面下。
 */

interface MenuRow {
  id: string
  parentId: string | null
  code: string
  title: string
  path: string | null
  icon: string | null
  menuType: 'MENU' | 'BUTTON'
  permission: string | null
  sortOrder: number
  enabled: boolean
  version: number
}

interface RoleRow {
  id: string
  code: string
  name: string
  description: string | null
  builtin: boolean
  enabled: boolean
  version: number
  menuIds: string[]
  userCount: number
  updatedAt: string
}

function seedMenus(): MenuRow[] {
  return [
    {
      id: 'menu-management',
      parentId: null,
      code: 'management',
      title: '业务管理',
      path: '#/management',
      icon: '管',
      menuType: 'MENU',
      permission: 'system:manage',
      sortOrder: 40,
      enabled: true,
      version: 0,
    },
    {
      id: 'menu-incidents',
      parentId: null,
      code: 'incidents',
      title: '事件管理',
      path: '#/incidents',
      icon: '事',
      menuType: 'MENU',
      permission: 'incident:read',
      sortOrder: 10,
      enabled: true,
      version: 0,
    },
    {
      id: 'btn-user-add',
      parentId: 'menu-management',
      code: 'user-add',
      title: '新增账号',
      path: null,
      icon: null,
      menuType: 'BUTTON',
      permission: 'system:user:add',
      sortOrder: 10,
      enabled: true,
      version: 3,
    },
    {
      id: 'btn-role-edit',
      parentId: 'menu-management',
      code: 'role-edit',
      title: '编辑角色',
      path: null,
      icon: null,
      menuType: 'BUTTON',
      permission: 'system:role:edit',
      sortOrder: 40,
      enabled: true,
      version: 1,
    },
  ]
}

function seedRoles(menus: MenuRow[]): RoleRow[] {
  return [
    {
      id: 'role-admin',
      code: 'ADMIN',
      name: '管理员',
      description: '全部菜单与按钮权限',
      builtin: true,
      enabled: true,
      version: 0,
      menuIds: menus.map((menu) => menu.id),
      userCount: 1,
      updatedAt: '2026-11-16T01:00:00Z',
    },
    {
      id: 'role-viewer',
      code: 'VIEWER',
      name: '只读查看员',
      description: '仅可浏览',
      builtin: true,
      enabled: true,
      version: 2,
      menuIds: ['menu-incidents'],
      userCount: 3,
      updatedAt: '2026-11-16T01:00:00Z',
    },
  ]
}

interface Recorded {
  method: string
  path: string
  body: Record<string, unknown>
}

interface Harness {
  writes: Recorded[]
  roles: RoleRow[]
  menus: MenuRow[]
}

/**
 * 统一的 RBAC 后端替身。
 *
 * 只实现管理页实际用到的六个接口，PUT 之后把结果写回内存数组，
 * 让保存后的 `load()` 能读到最新值（面板保存成功后会重新拉一次列表）。
 */
async function setup(page: Page): Promise<Harness> {
  const menus = seedMenus()
  const roles = seedRoles(menus)
  const writes: Recorded[] = []
  const harness: Harness = { writes, roles, menus }
  await page.route('**/api/v1/**', async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname.replace('/api/v1', '')
    const method = request.method()
    if (method !== 'GET' && method !== 'HEAD') {
      const body = (request.postDataJSON() ?? {}) as Record<string, unknown>
      writes.push({ method, path, body })
      if (method === 'DELETE') {
        // 删除后从内存里移除，让随后的 `load()` 看到真实的列表变化。
        if (path.startsWith('/admin/roles/')) removeById(harness.roles, path.slice('/admin/roles/'.length))
        if (path.startsWith('/admin/menus/')) removeById(harness.menus, path.slice('/admin/menus/'.length))
        return route.fulfill({ json: { code: 'OK', data: null } })
      }
      if (path.startsWith('/admin/roles/')) {
        const id = path.slice('/admin/roles/'.length)
        const saved = applyRole(harness, id, body)
        return route.fulfill({ json: { code: 'OK', data: saved } })
      }
      if (path.startsWith('/admin/menus/')) {
        const id = path.slice('/admin/menus/'.length)
        const saved = applyMenu(harness, id, body)
        return route.fulfill({ json: { code: 'OK', data: saved } })
      }
      return route.fulfill({ json: { code: 'OK', data: { ...body, version: 1 } } })
    }
    let data: unknown = []
    if (path === '/auth/me')
      data = {
        username: 'admin',
        roles: ['ROLE_ADMIN'],
        permissions: ['system:manage'],
        services: [],
        environments: [],
      }
    else if (path === '/admin/permissions') data = []
    else if (path === '/admin/roles') data = roles
    else if (path === '/admin/menus') data = menus
    else if (path === '/incidents') data = { items: [], total: 0, page: 1, size: 20 }
    return route.fulfill({ json: { code: 'OK', data } })
  })
  await mockSession(page)
  await page.goto('/')
  await page.locator('input[name=username]').fill('admin')
  await page.locator('input[name=password]').fill('test-password-123')
  await page.locator('form.login-card button').click()
  await expect(page.getByRole('link', { name: '事件管理', exact: true })).toBeVisible()
  return harness
}

/** 从内存数组里删掉指定 id 的记录，模拟后端的真实删除。 */
function removeById(rows: { id: string }[], id: string): void {
  const index = rows.findIndex((row) => row.id === id)
  if (index >= 0) rows.splice(index, 1)
}

function applyRole(harness: Harness, id: string, body: Record<string, unknown>): RoleRow {  const menuIds = Array.isArray(body.menuIds) ? (body.menuIds as string[]) : []
  const existing = harness.roles.find((role) => role.id === id)
  if (existing) {
    existing.code = String(body.code ?? existing.code)
    existing.name = String(body.name ?? existing.name)
    existing.description = (body.description as string | null) ?? null
    existing.enabled = body.enabled !== false
    existing.menuIds = menuIds
    existing.version += 1
    return existing
  }
  const created: RoleRow = {
    id,
    code: String(body.code ?? ''),
    name: String(body.name ?? ''),
    description: (body.description as string | null) ?? null,
    builtin: false,
    enabled: body.enabled !== false,
    version: 0,
    menuIds,
    userCount: 0,
    updatedAt: '2026-11-16T02:00:00Z',
  }
  harness.roles.push(created)
  return created
}

function applyMenu(harness: Harness, id: string, body: Record<string, unknown>): MenuRow {
  const existing = harness.menus.find((menu) => menu.id === id)
  if (existing) {
    Object.assign(existing, {
      parentId: (body.parentId as string | null) ?? null,
      code: String(body.code ?? existing.code),
      title: String(body.title ?? existing.title),
      path: (body.path as string | null) ?? null,
      icon: (body.icon as string | null) ?? null,
      menuType: (body.menuType as 'MENU' | 'BUTTON') ?? existing.menuType,
      permission: (body.permission as string | null) ?? null,
      sortOrder: Number(body.sortOrder ?? existing.sortOrder),
      enabled: body.enabled !== false,
      version: existing.version + 1,
    })
    return existing
  }
  const created: MenuRow = {
    id,
    parentId: (body.parentId as string | null) ?? null,
    code: String(body.code ?? ''),
    title: String(body.title ?? ''),
    path: (body.path as string | null) ?? null,
    icon: (body.icon as string | null) ?? null,
    menuType: (body.menuType as 'MENU' | 'BUTTON') ?? 'MENU',
    permission: (body.permission as string | null) ?? null,
    sortOrder: Number(body.sortOrder ?? 0),
    enabled: body.enabled !== false,
    version: 0,
  }
  harness.menus.push(created)
  return created
}

/** 打开「业务管理」并切到指定分栏。 */
async function openSection(page: Page, label: '角色' | '菜单与权限'): Promise<void> {
  await page.getByRole('link', { name: '业务管理', exact: true }).click()
  await page.getByRole('button', { name: label, exact: true }).click()
}

/**
 * 勾选菜单树里的节点。
 *
 * `el-tree` 的节点结构是 `.el-tree-node > .el-tree-node__content`，
 * 子节点挂在兄弟容器 `.el-tree-node__children` 里；用 `hasText` 过滤时
 * 祖先节点也会命中，因此取 `.last()` 得到节点自身。
 *
 * 复选框不是 `.el-tree-node__checkbox`，而是 `content` 里的
 * `<label class="el-checkbox">`（真实 input 被设为不可见），
 * 所以这里点 label 而不是 input。
 */
async function toggleTreeNode(page: Page, title: string): Promise<void> {
  const node = page.locator('.el-tree-node').filter({ hasText: title }).last()
  const checkbox = node.locator('> .el-tree-node__content .el-checkbox').first()
  await checkbox.scrollIntoViewIfNeeded()
  await checkbox.click()
}

/** `el-radio` 的真实 input 不可见，点它的 `<label>` 外层。 */
async function chooseRadio(page: Page, name: string): Promise<void> {
  const input = page.getByRole('radio', { name, exact: true }).first()
  await input.locator('xpath=ancestor::label[1]').click()
}

/**
 * 定位左侧列表里的记录按钮。
 *
 * 必须限定在 `.management-list` 内：标签栏的关闭按钮
 * （`aria-label="关闭 业务管理"`）也会命中 `getByRole('button', { name: /业务管理/ })`。
 */
function record(page: Page, text: string | RegExp): Locator {
  return page.locator('.management-list').getByRole('button', { name: text }).first()
}

test('角色页勾选按钮权限时自动补齐所属页面菜单', async ({ page }) => {
  const harness = await setup(page)
  await openSection(page, '角色')
  await expect(page.getByRole('heading', { name: '角色', exact: true })).toBeVisible()
  // 只读查看员初始只有「事件管理」一个页面节点。
  await record(page, /只读查看员/).click()
  await expect(page.getByLabel('角色编码')).toHaveValue('VIEWER')
  await toggleTreeNode(page, '新增账号')
  await page.getByRole('button', { name: '保存角色', exact: true }).click()
  await expect(page.getByText('角色已保存', { exact: true })).toBeVisible()
  const write = harness.writes.find((item) => item.path === '/admin/roles/role-viewer')
  expect(write?.method).toBe('PUT')
  expect(write?.body).toMatchObject({ expectedVersion: 2, code: 'VIEWER', name: '只读查看员' })
  // 勾了「新增账号」就必须带上父级「业务管理」，否则账号有权限却看不到入口。
  expect(new Set(write?.body.menuIds as string[])).toEqual(
    new Set(['menu-incidents', 'btn-user-add', 'menu-management']),
  )
})

test('内置角色的编码只读且不提供删除入口', async ({ page }) => {
  await setup(page)
  await openSection(page, '角色')
  await record(page, /管理员 ADMIN/).click()
  await expect(page.getByLabel('角色编码')).toHaveValue('ADMIN')
  await expect(page.getByLabel('角色编码')).toBeDisabled()
  await expect(page.getByRole('button', { name: '删除角色', exact: true })).toHaveCount(0)
  await expect(page.getByText('内置角色的编码不可修改，也不可删除。')).toBeVisible()
})

test('新建角色提交负版本号并由后端生成角色标识', async ({ page }) => {
  const harness = await setup(page)
  await openSection(page, '角色')
  await page.getByRole('button', { name: '新建角色', exact: true }).click()
  await page.getByLabel('角色编码').fill('AUDITOR')
  await page.getByLabel('角色名称').fill('审计员')
  await page.getByLabel('描述').fill('只读审计，不参与处置')
  await toggleTreeNode(page, '编辑角色')
  await page.getByRole('button', { name: '保存角色', exact: true }).click()
  await expect(page.getByText('角色已保存', { exact: true })).toBeVisible()
  const write = harness.writes.find((item) => item.path.startsWith('/admin/roles/role-'))
  expect(write?.body).toMatchObject({
    expectedVersion: -1,
    code: 'AUDITOR',
    name: '审计员',
    description: '只读审计，不参与处置',
    enabled: true,
  })
  expect(write?.body.menuIds).toEqual(
    expect.arrayContaining(['btn-role-edit', 'menu-management']),
  )
  // 保存后重新拉列表，新角色出现在左侧。
  await expect(record(page, /审计员 AUDITOR/)).toBeVisible()
})

test('菜单页按父级缩进展示并区分页面与按钮节点', async ({ page }) => {
  await setup(page)
  await openSection(page, '菜单与权限')
  await expect(page.getByRole('heading', { name: '菜单与权限标识' })).toBeVisible()
  // 页面菜单排在按钮之前（sortOrder 10 < 40），按钮挂在「业务管理」之下。
  const management = record(page, /业务管理/)
  const addButton = record(page, /新增账号/)
  await expect(management).toContainText('页面')
  await expect(addButton).toContainText('按钮')
  const managementBox = await management.boundingBox()
  const addButtonBox = await addButton.boundingBox()
  expect(addButtonBox!.x).toBeGreaterThan(managementBox!.x)
  // 按钮节点没有路由路径输入，页面节点才有。
  await addButton.click()
  await expect(page.getByLabel('按钮权限标识')).toHaveValue('system:user:add')
  await expect(page.getByLabel('路由路径')).toHaveCount(0)
  await management.click()
  await expect(page.getByLabel('路由路径')).toHaveValue('#/management')
})

test('按钮权限缺少上级菜单时阻止提交并给出提示', async ({ page }) => {
  const harness = await setup(page)
  await openSection(page, '菜单与权限')
  await page.getByRole('button', { name: '新建菜单', exact: true }).click()
  await chooseRadio(page, '按钮权限')
  await page.getByLabel('菜单编码').fill('carbon-add')
  await page.getByLabel('菜单标题').fill('新增碳排')
  await page.getByLabel('按钮权限标识').fill('system:carbon:add')
  await page.getByRole('button', { name: '保存菜单', exact: true }).click()
  await expect(page.getByText('按钮权限必须挂在某个页面菜单下')).toBeVisible()
  expect(harness.writes.some((item) => item.path.startsWith('/admin/menus/'))).toBe(false)
})

test('编辑菜单携带当前版本并回写排序与标题', async ({ page }) => {
  const harness = await setup(page)
  await openSection(page, '菜单与权限')
  await record(page, /新增账号/).click()
  await page.getByLabel('菜单标题').fill('新增账号（审核）')
  await page.getByLabel('排序（数值越小越靠前）').fill('5')
  await page.getByRole('button', { name: '保存菜单', exact: true }).click()
  await expect(page.getByText('菜单已保存', { exact: true })).toBeVisible()
  const write = harness.writes.find((item) => item.path === '/admin/menus/btn-user-add')
  expect(write?.body).toMatchObject({
    expectedVersion: 3,
    parentId: 'menu-management',
    code: 'user-add',
    title: '新增账号（审核）',
    menuType: 'BUTTON',
    permission: 'system:user:add',
    sortOrder: 5,
    enabled: true,
  })
  await expect(record(page, /新增账号（审核）/)).toBeVisible()
})

test('删除自定义角色后回到新建态并刷新列表', async ({ page }) => {
  const harness = await setup(page)
  harness.roles.push({
    id: 'role-temp',
    code: 'TEMP',
    name: '临时角色',
    description: null,
    builtin: false,
    enabled: true,
    version: 0,
    menuIds: ['menu-incidents'],
    userCount: 0,
    updatedAt: '2026-11-16T01:00:00Z',
  })
  await openSection(page, '角色')
  await record(page, /临时角色 TEMP/).click()
  await page.getByRole('button', { name: '删除角色', exact: true }).click()
  await page.getByRole('button', { name: '删除', exact: true }).click()
  await expect(page.getByText('角色已删除', { exact: true })).toBeVisible()
  expect(harness.writes.some((item) => item.path === '/admin/roles/role-temp')).toBe(true)
  await expect(record(page, /临时角色 TEMP/)).toHaveCount(0)
  await expect(page.getByLabel('角色编码')).toHaveValue('')
})
