import type { Page } from '@playwright/test'

/**
 * 默认导航视图：与 V61 迁移脚本里的内置菜单保持一致，
 * 让未单独 mock `/auth/profile` 的用例也能拿到完整的侧边栏与按钮权限。
 */
export const defaultProfile = {
  username: 'admin',
  roles: ['ADMIN'],
  menus: [
    menu('menu-incidents', 'incidents', '事件管理', 10, 'incident:read'),
    menu('menu-dashboard', 'dashboard', '总览', 20, 'dashboard:read'),
    menu('menu-knowledge', 'knowledge', '知识库', 30, 'knowledge:read'),
    menu('menu-management', 'management', '业务管理', 40, 'system:manage'),
    menu('menu-operations', 'operations', '运营看板', 50, 'operations:read'),
    menu('menu-work-orders', 'work-orders', '工单列表', 60, 'ticket:read'),
    menu('menu-reliability', 'reliability', '消息可靠性', 70, 'reliability:read'),
  ],
  permissions: [
    'incident:read',
    'incident:write',
    'note:write',
    'diagnosis:run',
    'dashboard:read',
    'knowledge:read',
    'knowledge:write',
    'knowledge:evaluate',
    'system:manage',
    'system:user:add',
    'system:user:edit',
    'system:role:add',
    'system:role:edit',
    'system:menu:edit',
    'operations:read',
    'ticket:read',
    'ticket:request',
    'ticket:approve',
    'ticket:execute',
    'ticket:assign',
    'reliability:read',
    'tool:run',
    'cost:read',
  ],
  services: [],
  environments: [],
}

function menu(id: string, code: string, title: string, sortOrder: number, permission: string) {
  return {
    id,
    parentId: null,
    code,
    title,
    path: '#/' + code,
    icon: title.slice(0, 1),
    menuType: 'MENU',
    permission,
    sortOrder,
    enabled: true,
    version: 0,
  }
}

/**
 * 统一的登录态 mock：登录、登出与导航视图。
 * 用例若需要自定义菜单或权限，可在 `mockSession` 之后再次 `page.route` 覆盖，
 * Playwright 以最后注册的路由优先。
 */
export async function mockSession(page: Page): Promise<void> {
  await page.route('**/api/v1/auth/login', (route) =>
    route.fulfill({
      json: { data: { accessToken: 'browser-test-session', expiresAt: '2099-01-01T00:00:00Z' } },
    }),
  )
  await page.route('**/api/v1/auth/logout', (route) =>
    route.fulfill({ json: { data: { revoked: true } } }),
  )
  await page.route('**/api/v1/auth/profile', (route) =>
    route.fulfill({ json: { data: defaultProfile } }),
  )
}
