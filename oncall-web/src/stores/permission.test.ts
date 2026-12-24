import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { usePermissionStore } from '@/stores/permission'
import type { MenuNode, Profile } from '@/api/rbac'
import { navigation as fallbackNavigation } from '@/router/navigation'

const fetchProfile = vi.hoisted(() => vi.fn())
vi.mock('@/api/rbac', () => ({ fetchProfile }))

function menu(overrides: Partial<MenuNode>): MenuNode {
  return {
    id: 'menu',
    parentId: null,
    code: 'incidents',
    title: '事件管理',
    path: '#/incidents',
    icon: '事',
    menuType: 'MENU',
    permission: null,
    sortOrder: 10,
    enabled: true,
    version: 0,
    ...overrides,
  }
}

function profile(overrides: Partial<Profile> = {}): Profile {
  return {
    username: 'operator',
    roles: ['ONCALL'],
    menus: [menu({})],
    permissions: ['incident:write'],
    services: [],
    environments: [],
    ...overrides,
  }
}

beforeEach(() => setActivePinia(createPinia()))
afterEach(() => {
  vi.resetAllMocks()
})

it('侧边栏只取顶层启用菜单并按 sortOrder 排序', async () => {
  fetchProfile.mockResolvedValue(
    profile({
      menus: [
        menu({ id: 'menu-work-orders', code: 'work-orders', title: '工单列表', sortOrder: 60 }),
        menu({ id: 'menu-incidents', code: 'incidents', title: '事件管理', sortOrder: 10 }),
        menu({ id: 'menu-disabled', code: 'reliability', enabled: false, sortOrder: 5 }),
        menu({
          id: 'btn-incident-handle',
          parentId: 'menu-incidents',
          code: 'incident-handle',
          menuType: 'BUTTON',
          permission: 'incident:write',
          sortOrder: 1,
        }),
      ],
    }),
  )
  const store = usePermissionStore()
  await store.load('Bearer token')
  expect(store.navigation.map((entry) => entry.kind)).toEqual(['incidents', 'work-orders'])
  expect(store.navigation[0]?.icon).toBe('事')
})

it('同序号的菜单按编码稳定排序，缺图标时退回标题首字', async () => {
  fetchProfile.mockResolvedValue(
    profile({
      menus: [
        menu({ id: 'menu-b', code: 'work-orders', title: '工单列表', icon: null, sortOrder: 10 }),
        menu({ id: 'menu-a', code: 'incidents', title: '事件管理', icon: null, sortOrder: 10 }),
      ],
    }),
  )
  const store = usePermissionStore()
  await store.load('Bearer token')
  expect(store.navigation.map((entry) => entry.kind)).toEqual(['incidents', 'work-orders'])
  expect(store.navigation.map((entry) => entry.icon)).toEqual(['事', '工'])
})

it('权限标识只来自后端扁平列表，按钮判定不受菜单节点影响', async () => {
  fetchProfile.mockResolvedValue(
    profile({
      menus: [menu({ permission: 'incident:read' })],
      permissions: ['incident:write'],
    }),
  )
  const store = usePermissionStore()
  await store.load('Bearer token')
  expect(store.can('incident:write')).toBe(true)
  expect(store.can('incident:read')).toBe(false)
  expect(store.canAny('ticket:approve', 'incident:write')).toBe(true)
  expect(store.canAny('ticket:approve')).toBe(false)
})

it('ADMIN 角色由后端角色列表判定', async () => {
  fetchProfile.mockResolvedValue(profile({ roles: ['ADMIN', 'ONCALL'] }))
  const store = usePermissionStore()
  await store.load('Bearer token')
  expect(store.isAdmin).toBe(true)
  fetchProfile.mockResolvedValue(profile({ roles: ['VIEWER'] }))
  await store.load('Bearer token')
  expect(store.isAdmin).toBe(false)
})

it('带 ROLE_ 前缀的角色编码同样识别为管理员', async () => {
  // `/auth/me` 走 Spring getAuthorities() 会带前缀，`/auth/profile` 不带；
  // 两种数据源都不能让管理入口消失。
  fetchProfile.mockResolvedValue(profile({ roles: ['ROLE_ADMIN'] }))
  const store = usePermissionStore()
  await store.load('Bearer token')
  expect(store.isAdmin).toBe(true)
  fetchProfile.mockResolvedValue(profile({ roles: ['ROLE_ONCALL', 'ROLE_ADMIN'] }))
  await store.load('Bearer token')
  expect(store.isAdmin).toBe(true)
  fetchProfile.mockResolvedValue(profile({ roles: ['ROLE_VIEWER'] }))
  await store.load('Bearer token')
  expect(store.isAdmin).toBe(false)
})

it('菜单接口失败时退回静态导航，但按钮权限一律为空', async () => {
  fetchProfile.mockRejectedValue(new Error('网络中断'))
  const store = usePermissionStore()
  await store.load('Bearer token')
  expect(store.failed).toBe(true)
  expect(store.loaded).toBe(true)
  expect(store.navigation).toEqual(fallbackNavigation)
  expect(store.can('incident:write')).toBe(false)
  expect(store.permissions.size).toBe(0)
})

it('菜单树为空时也退回静态导航，避免登录后白屏', async () => {
  fetchProfile.mockResolvedValue(profile({ menus: [] }))
  const store = usePermissionStore()
  await store.load('Bearer token')
  expect(store.navigation).toEqual(fallbackNavigation)
  expect(store.failed).toBe(false)
})

it('reset 清空登录态，切换账号不会残留上一个人的菜单', async () => {
  fetchProfile.mockResolvedValue(profile())
  const store = usePermissionStore()
  await store.load('Bearer token')
  expect(store.loaded).toBe(true)
  store.reset()
  expect(store.loaded).toBe(false)
  expect(store.profile).toBeUndefined()
  expect(store.permissions.size).toBe(0)
  expect(store.navigation).toEqual(fallbackNavigation)
})
