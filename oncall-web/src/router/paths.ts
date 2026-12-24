import type { IncidentFilters } from '@/types'
import type { ManagementKind } from '@/utils/management'

export const incidentPanels = [
  'timeline',
  'alerts',
  'diagnosis',
  'evidence',
  'tickets',
  'postmortems',
  'business',
  'trace',
  'relations',
  'silences',
] as const
export type IncidentPanel = (typeof incidentPanels)[number]
export type ManagementSection =
  | ManagementKind
  | 'roles'
  | 'menus'
  | 'dependency-rules'
  | 'maintenance-silences'
  | 'notification-channels'
export type WorkspaceRoute =
  | {
      kind: 'incidents'
      id?: string
      panel: IncidentPanel
      workOrderId?: string
      filters: IncidentFilters
    }
  | { kind: 'knowledge'; id?: string }
  | { kind: 'management'; section: ManagementSection }
  | { kind: 'dashboard' | 'operations' | 'reliability' }
  | { kind: 'work-orders'; mine?: boolean; service?: string; environment?: string }

export const emptyIncidentFilters: IncidentFilters = {
  page: 1,
  size: 20,
  status: '',
  environment: '',
  service: '',
  severity: '',
  assigneeId: '',
  unassigned: false,
  source: '',
  from: '',
  to: '',
}

/** 九项筛选里需要写进地址栏的字符串键。 */
export const incidentFilterKeys = [
  'status',
  'environment',
  'service',
  'severity',
  'assigneeId',
  'source',
  'from',
  'to',
] as const

/**
 * 生成 hash 形式的地址，供 `<a href>` 与 `router.push` 共用。
 * 返回值的 `#` 前缀是浏览器锚点语义，路由跳转时用 `routeLocation` 去掉。
 */
export function routePath(route: WorkspaceRoute): string {
  const root = '#/' + route.kind
  if (route.kind === 'incidents') {
    const query = new URLSearchParams()
    for (const key of incidentFilterKeys) {
      if (route.filters[key]) query.set(key, route.filters[key])
    }
    if (route.filters.unassigned) query.set('unassigned', 'true')
    if (route.filters.page > 1) query.set('page', String(route.filters.page))
    if (route.id && route.panel === 'tickets' && route.workOrderId)
      query.set('workOrder', route.workOrderId)
    const detail = route.id
      ? '/' + encodeURIComponent(route.id) + (route.panel === 'timeline' ? '' : '/' + route.panel)
      : ''
    return root + detail + (query.size ? '?' + query : '')
  }
  if (route.kind === 'work-orders') {
    const query = new URLSearchParams()
    if (route.mine) query.set('mine', 'true')
    if (route.service) query.set('service', route.service)
    if (route.environment) query.set('environment', route.environment)
    return root + (query.size ? '?' + query : '')
  }
  if (route.kind === 'knowledge' && route.id) return root + '/' + encodeURIComponent(route.id)
  if (route.kind === 'management' && route.section !== 'users') return root + '/' + route.section
  return root
}

/** 与 `routePath` 同源，但去掉 `#`，用于 `router.push`/`router.replace`。 */
export function routeLocation(route: WorkspaceRoute): string {
  return routePath(route).replace(/^#/, '')
}
