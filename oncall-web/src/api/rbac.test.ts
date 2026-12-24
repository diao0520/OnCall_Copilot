import { afterEach, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/client'
import { fetchProfile, rbacApi } from '@/api/rbac'
import type { MenuNode, Profile, RoleNode } from '@/api/rbac'

afterEach(() => vi.unstubAllGlobals())

const profile: Profile = {
  username: 'operator',
  roles: ['ONCALL'],
  menus: [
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
  ],
  permissions: ['incident:write'],
  services: ['order-service'],
  environments: ['dev'],
}

function respond(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status })
}

it('导航视图走 /auth/profile 并带 Bearer 令牌', async () => {
  const fetcher = vi.fn().mockResolvedValue(respond({ data: profile }))
  vi.stubGlobal('fetch', fetcher)
  expect(await fetchProfile('Bearer token')).toEqual(profile)
  expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/auth/profile')
  expect(new Headers(fetcher.mock.calls[0]?.[1].headers).get('Authorization')).toBe('Bearer token')
})

it('导航视图缺字段时按无效响应处理，避免菜单树半残', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(respond({ data: { username: 'operator', roles: [] } })),
  )
  await expect(fetchProfile('Bearer token')).rejects.toMatchObject({
    code: 'INVALID_RESPONSE',
    message: '导航配置格式不正确',
  })
})

it('角色与菜单维护使用 PUT/DELETE 且路径参数经过编码', async () => {
  // Response 的 body 只能消费一次，多次调用必须各自新建实例。
  const fetcher = vi.fn().mockImplementation(async () => respond({ data: null }))
  vi.stubGlobal('fetch', fetcher)
  const api = rbacApi('Bearer token')
  await api.deleteRole('role-admin', undefined)
  expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/admin/roles/role-admin')
  expect(fetcher.mock.calls[0]?.[1].method).toBe('DELETE')

  await api.deleteMenu('menu/with space', undefined)
  expect(fetcher.mock.calls[1]?.[0]).toBe('/api/v1/admin/menus/menu%2Fwith%20space')

  await api.assignRoles('a b', 3, ['role-viewer'])
  expect(fetcher.mock.calls[2]?.[0]).toBe('/api/v1/admin/users/a%20b/roles')
  expect(fetcher.mock.calls[2]?.[1].method).toBe('PUT')
  expect(JSON.parse(fetcher.mock.calls[2]?.[1].body)).toEqual({
    expectedVersion: 3,
    roleIds: ['role-viewer'],
  })
})

it('保存角色提交乐观锁版本与菜单集合', async () => {
  const saved: RoleNode = {
    id: 'role-oncall',
    code: 'ONCALL',
    name: '值班操作员',
    description: null,
    builtin: true,
    enabled: true,
    version: 4,
    menuIds: ['menu-incidents'],
    userCount: 2,
    updatedAt: '2026-12-15T12:00:00Z',
  }
  const fetcher = vi.fn().mockResolvedValue(respond({ data: saved }))
  vi.stubGlobal('fetch', fetcher)
  expect(
    await rbacApi('Bearer token').saveRole('role-oncall', {
      expectedVersion: 3,
      code: 'ONCALL',
      name: '值班操作员',
      enabled: true,
      menuIds: ['menu-incidents'],
    }),
  ).toEqual(saved)
  expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/admin/roles/role-oncall')
  expect(JSON.parse(fetcher.mock.calls[0]?.[1].body).expectedVersion).toBe(3)
})

it('菜单节点提交按钮权限标识与排序', async () => {
  const menu: MenuNode = {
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
    version: 0,
  }
  const fetcher = vi.fn().mockResolvedValue(respond({ data: menu }))
  vi.stubGlobal('fetch', fetcher)
  await rbacApi('Bearer token').saveMenu('btn-user-add', {
    expectedVersion: 0,
    parentId: 'menu-management',
    code: 'user-add',
    title: '新增账号',
    menuType: 'BUTTON',
    permission: 'system:user:add',
    sortOrder: 10,
    enabled: true,
  })
  const body = JSON.parse(fetcher.mock.calls[0]?.[1].body)
  expect(body.permission).toBe('system:user:add')
  expect(body.menuType).toBe('BUTTON')
})

it('列表读取走 GET /admin/roles 与 /admin/menus', async () => {
  const fetcher = vi.fn().mockImplementation(async () => respond({ data: [] }))
  vi.stubGlobal('fetch', fetcher)
  const api = rbacApi('Bearer token')
  expect(await api.roles()).toEqual([])
  expect(await api.menus()).toEqual([])
  expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/admin/roles')
  expect(fetcher.mock.calls[1]?.[0]).toBe('/api/v1/admin/menus')
  expect(fetcher.mock.calls[0]?.[1].method).toBeUndefined()
})

it('服务端拒绝时抛出带状态码的 ApiError，不静默吞掉权限失败', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(respond({ code: 'FORBIDDEN', message: '缺少 system:role:edit' }, 403)),
  )
  const error = await rbacApi('Bearer token')
    .deleteRole('role-admin', undefined)
    .catch((cause: unknown) => cause)
  expect(error).toBeInstanceOf(ApiError)
  expect(error).toMatchObject({ status: 403, code: 'FORBIDDEN', message: '缺少 system:role:edit' })
})
