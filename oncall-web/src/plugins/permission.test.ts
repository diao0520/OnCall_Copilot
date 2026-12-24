import { beforeEach, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import type { ObjectDirective } from 'vue'
import { permissionDirective } from '@/plugins/permission'
import { usePermissionStore } from '@/stores/permission'
import type { MenuNode, Profile } from '@/api/rbac'

const fetchProfile = vi.hoisted(() => vi.fn())
vi.mock('@/api/rbac', () => ({ fetchProfile }))

/**
 * `Directive` 是函数式与对象式指令的联合类型，直接读 `.mounted` 通不过类型检查；
 * 这里显式收窄成对象式指令再取钩子。指令钩子实际只用到前两个参数，
 * 后两个（vnode / prevVnode）在单元测试里没有意义，用空对象占位。
 */
const hook = (permissionDirective as ObjectDirective<HTMLElement, unknown>).mounted!
const mounted = (el: HTMLElement, binding: unknown) =>
  hook(el, binding as never, {} as never, null)

/** 最小元素桩：指令只用到 parentNode.removeChild，不需要真实 DOM。 */
function element() {
  const remove = vi.fn()
  const parent = { removeChild: remove }
  const node = { parentNode: parent } as unknown as HTMLElement
  return { node, remove }
}

function binding(value: unknown, all = false) {
  return { value, modifiers: all ? { all: true } : {} } as never
}

async function granted(permissions: string[]) {
  const menu: MenuNode = {
    id: 'menu-incidents',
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
  }
  const profile: Profile = {
    username: 'operator',
    roles: ['ONCALL'],
    menus: [menu],
    permissions,
    services: [],
    environments: [],
  }
  fetchProfile.mockResolvedValue(profile)
  await usePermissionStore().load('Bearer token')
}

beforeEach(() => setActivePinia(createPinia()))

it('拥有权限时保留元素', async () => {
  await granted(['system:user:add'])
  const { node, remove } = element()
  mounted(node, binding('system:user:add'))
  expect(remove).not.toHaveBeenCalled()
})

it('缺少权限时从文档中移除元素，而不是仅隐藏', async () => {
  await granted(['system:user:edit'])
  const { node, remove } = element()
  mounted(node, binding('system:user:add'))
  expect(remove).toHaveBeenCalledWith(node)
})

it('数组默认任意命中，.all 修饰符要求全部命中', async () => {
  await granted(['a', 'b'])
  const any = element()
  mounted(any.node, binding(['a', 'c']))
  expect(any.remove).not.toHaveBeenCalled()

  const all = element()
  mounted(all.node, binding(['a', 'c'], true))
  expect(all.remove).toHaveBeenCalled()
})

it('空权限表达式不做裁剪，避免误删无要求的元素', async () => {
  await granted([])
  for (const value of ['', undefined, null, []]) {
    const { node, remove } = element()
    mounted(node, binding(value))
    expect(remove).not.toHaveBeenCalled()
  }
})

it('元素已被移除（无 parentNode）时不抛错', async () => {
  await granted([])
  const orphan = { parentNode: null } as unknown as HTMLElement
  expect(() => mounted(orphan, binding('incident:write'))).not.toThrow()
})

it('登录失败未加载权限时一律隐藏按钮（安全侧失败）', () => {
  const { node, remove } = element()
  mounted(node, binding('incident:write'))
  expect(remove).toHaveBeenCalled()
})
