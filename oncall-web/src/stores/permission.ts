import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { fetchProfile } from '@/api/rbac'
import type { MenuNode, Profile } from '@/api/rbac'
import { navigation as fallbackNavigation } from '@/router/navigation'
import type { NavigationEntry } from '@/router/navigation'
import type { WorkspaceRoute } from '@/router/paths'

/**
 * RBAC 前端状态：登录后从 `/auth/profile` 取回菜单树与权限标识，
 * 侧边栏导航与按钮开关都从这里派生，不再依赖硬编码列表。
 *
 * 菜单接口失败时保留静态导航作为兜底，避免登录成功却进不去工作台；
 * 此时按钮权限一律视为无权限（安全侧失败），只在控制台留痕。
 */
export const usePermissionStore = defineStore('permission', () => {
  const profile = ref<Profile>()
  const loaded = ref(false)
  const failed = ref(false)

  /** 当前账号拥有的按钮级权限标识，如 `system:carbon:add`。 */
  const permissions = computed<ReadonlySet<string>>(
    () => new Set(profile.value?.permissions ?? []),
  )

  const roles = computed<readonly string[]>(() => profile.value?.roles ?? [])

  /** 角色编码可能带 `ROLE_` 前缀（`/auth/me`）或不带（`/auth/profile`），统一去前缀比较。 */
  const isAdmin = computed(() =>
    roles.value.some((role) => role.replace(/^ROLE_/, '') === 'ADMIN'),
  )

  /** 侧边栏条目：由后端 MENU 节点按 sortOrder 生成，失败时退回静态列表。 */
  const navigation = computed<readonly NavigationEntry[]>(() => {
    const nodes = menuTree()
    if (!nodes.length) return fallbackNavigation
    return nodes.map((node) => ({
      kind: node.code as WorkspaceRoute['kind'],
      label: node.title,
      icon: node.icon || node.title.slice(0, 1),
    }))
  })

  /** 顶层 MENU 节点，已按 sortOrder 排序且仅保留启用的。 */
  function menuTree(): MenuNode[] {
    const menus = profile.value?.menus ?? []
    return menus
      .filter((node) => node.menuType === 'MENU' && node.enabled && !node.parentId)
      .slice()
      .sort((left, right) => left.sortOrder - right.sortOrder || left.code.localeCompare(right.code))
  }

  function can(permission: string): boolean {
    return permissions.value.has(permission)
  }

  function canAny(...required: string[]): boolean {
    return required.some((permission) => permissions.value.has(permission))
  }

  async function load(authorization: string): Promise<void> {
    try {
      profile.value = await fetchProfile(authorization)
      failed.value = false
    } catch (cause: unknown) {
      profile.value = undefined
      failed.value = true
      console.warn('加载导航与权限失败，使用静态导航并禁用按钮权限：' + describe(cause))
    } finally {
      loaded.value = true
    }
  }

  function reset(): void {
    profile.value = undefined
    loaded.value = false
    failed.value = false
  }

  return {
    profile,
    loaded,
    failed,
    permissions,
    roles,
    isAdmin,
    navigation,
    can,
    canAny,
    load,
    reset,
  }
})

function describe(cause: unknown): string {
  return cause instanceof Error ? cause.message : String(cause)
}
