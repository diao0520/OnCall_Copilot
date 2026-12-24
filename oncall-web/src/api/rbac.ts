import { ApiError, createApi } from '@/api/client'

/** 菜单节点：MENU 承载页面路由，BUTTON 承载按钮级权限标识。 */
export interface MenuNode {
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

export interface RoleNode {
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

/** 登录后拉取的导航视图：菜单树 + 扁平权限标识。 */
export interface Profile {
  username: string
  roles: string[]
  menus: MenuNode[]
  permissions: string[]
  services: string[]
  environments: string[]
}

export interface RolePayload {
  expectedVersion: number
  code: string
  name: string
  description?: string
  enabled: boolean
  menuIds: string[]
}

export interface MenuPayload {
  expectedVersion: number
  parentId?: string | null
  code: string
  title: string
  path?: string
  icon?: string
  menuType: 'MENU' | 'BUTTON'
  permission?: string
  sortOrder: number
  enabled: boolean
}

function validProfile(value: Profile): boolean {
  return (
    !!value &&
    typeof value.username === 'string' &&
    Array.isArray(value.roles) &&
    Array.isArray(value.menus) &&
    Array.isArray(value.permissions)
  )
}

/**
 * 读取当前账号的导航视图。服务端不可用或返回结构异常时抛出，
 * 由调用方决定回退到静态导航，避免整个工作台因为菜单接口失败而无法进入。
 */
export async function fetchProfile(authorization: string): Promise<Profile> {
  const profile = await createApi(authorization).request<Profile>('/auth/profile')
  if (!validProfile(profile))
    throw new ApiError(200, 'INVALID_RESPONSE', '导航配置格式不正确')
  return profile
}

export function rbacApi(authorization: string) {
  const api = createApi(authorization)
  return {
    roles: (signal?: AbortSignal) => api.request<RoleNode[]>('/admin/roles', { signal }),
    saveRole: (id: string, body: RolePayload, signal?: AbortSignal) =>
      api.request<RoleNode>('/admin/roles/' + encodeURIComponent(id), {
        method: 'PUT',
        body: JSON.stringify(body),
        signal,
      }),
    deleteRole: (id: string, signal?: AbortSignal) =>
      api.request<null>('/admin/roles/' + encodeURIComponent(id), {
        method: 'DELETE',
        signal,
      }),
    menus: (signal?: AbortSignal) => api.request<MenuNode[]>('/admin/menus', { signal }),
    saveMenu: (id: string, body: MenuPayload, signal?: AbortSignal) =>
      api.request<MenuNode>('/admin/menus/' + encodeURIComponent(id), {
        method: 'PUT',
        body: JSON.stringify(body),
        signal,
      }),
    deleteMenu: (id: string, signal?: AbortSignal) =>
      api.request<null>('/admin/menus/' + encodeURIComponent(id), {
        method: 'DELETE',
        signal,
      }),
    assignRoles: (username: string, expectedVersion: number, roleIds: string[]) =>
      api.request<null>('/admin/users/' + encodeURIComponent(username) + '/roles', {
        method: 'PUT',
        body: JSON.stringify({ expectedVersion, roleIds }),
      }),
  }
}
