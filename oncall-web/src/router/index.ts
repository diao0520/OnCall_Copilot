import { createRouter, createWebHashHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import NProgress from '@/plugins/progress'
import { usePermissionStore } from '@/stores/permission'
import { useSessionStore } from '@/stores/session'
import { incidentPanels } from './paths'
import type { ManagementSection, WorkspaceRoute } from './paths'

const DefaultLayout = () => import('@/layouts/DefaultLayout.vue')
const LoginView = () => import('@/views/login/index.vue')
const IncidentsView = () => import('@/views/incidents/index.vue')
const KnowledgeWorkspace = () => import('@/views/knowledge/index.vue')
const ManagementWorkspace = () => import('@/views/management/index.vue')
const OperationsWorkspace = () => import('@/views/operations/index.vue')
const WorkOrderWorkspace = () => import('@/views/work-orders/index.vue')
const ReliabilityWorkspace = () => import('@/views/reliability/index.vue')

export const managementSections: ManagementSection[] = [
  'roles',
  'menus',
  'users',
  'sources',
  'rules',
  'routes',
  'dependency-rules',
  'maintenance-silences',
  'notification-channels',
]

export function parseManagementSection(value: unknown): ManagementSection {
  return managementSections.find((section) => section === value) ?? 'users'
}

export function parseIncidentPanel(value: unknown) {
  return incidentPanels.find((panel) => panel === value) ?? 'timeline'
}

const routes: RouteRecordRaw[] = [
  { path: '/login', name: 'login', component: LoginView },
  {
    path: '/',
    component: DefaultLayout,
    meta: { workspace: true },
    children: [
      { path: '', redirect: '/incidents' },
      { path: 'incidents', name: 'incidents', component: IncidentsView },
      { path: 'incidents/:id', name: 'incident', component: IncidentsView },
      { path: 'incidents/:id/:panel', name: 'incident-panel', component: IncidentsView },
      { path: 'dashboard', name: 'dashboard', component: OperationsWorkspace },
      { path: 'operations', name: 'operations', component: OperationsWorkspace },
      { path: 'reliability', name: 'reliability', component: ReliabilityWorkspace },
      { path: 'work-orders', name: 'work-orders', component: WorkOrderWorkspace },
      { path: 'knowledge', name: 'knowledge', component: KnowledgeWorkspace },
      { path: 'knowledge/:id', name: 'knowledge-document', component: KnowledgeWorkspace },
      { path: 'management', name: 'management', component: ManagementWorkspace },
      {
        path: 'management/:section',
        name: 'management-section',
        component: ManagementWorkspace,
      },
    ],
  },
  { path: '/:pathMatch(.*)*', redirect: '/incidents' },
]

/**
 * 诊断报告里的证据锚点（`#v-1-tool-xxx`）是浏览器原生 fragment 定位，
 * 不是路由地址。vue-router 的 hash history 会把任何 hash 变化当作导航，
 * 一旦改写 hash，浏览器就会丢掉 `:target`。因此这里在 history 层把这类
 * fragment 直接过滤掉：浏览器自己完成滚动与 `:target` 计算，路由不变。
 */
const anchorPattern = /^#\/?v-[^/]*-(?:tool|knowledge)-/

function isEvidenceAnchor(hash: string): boolean {
  return anchorPattern.test(hash)
}

const history = createWebHashHistory()
const listen = history.listen.bind(history)
history.listen = (callback) =>
  listen((to, from, info) => {
    if (isEvidenceAnchor(window.location.hash)) return
    callback(to, from, info)
  })

export const router = createRouter({
  history,
  routes,
})

/**
 * 会话只存在于内存中，因此未登录时任何工作区地址都会先落到登录页，
 * 并在登录成功后回到原地址（含查询参数）。
 *
 * 登录后的第一次导航会先拉取 RBAC 导航视图（菜单树 + 按钮权限），
 * 之后再按菜单节点校验目标工作区是否在授权范围内。
 *
 * 进度条只在真正发生导航时启动：证据锚点被 history 层过滤掉，
 * 不会走到这里，所以不会出现"页面没动但进度条一直跑"的情况。
 */
router.beforeEach(async (to) => {
  NProgress.start()
  const session = useSessionStore()
  if (to.name === 'login') {
    if (session.authorization) {
      const permission = usePermissionStore()
      if (!permission.loaded) await permission.load(session.authorization)
      NProgress.done()
      return { name: permission.navigation[0]?.kind ?? 'incidents' }
    }
    return true
  }
  if (!session.authorization) {
    const redirect = to.fullPath === '/' ? undefined : to.fullPath
    NProgress.done()
    return { name: 'login', query: redirect ? { redirect } : {} }
  }
  const permission = usePermissionStore()
  if (!permission.loaded) await permission.load(session.authorization)
  if (permitted(String(to.name ?? ''), permission)) return true
  // 无权访问时退到该账号菜单里的第一个工作区；菜单为空则停在登录页。
  const landing = permission.navigation[0]?.kind
  if (!landing || landing === workspaceCode(String(to.name ?? ''))) {
    NProgress.done()
    return { name: 'login' }
  }
  return { name: landing }
})

/** 菜单节点决定页面可见性；权限接口失败时不做拦截，避免整站不可用。 */
function permitted(
  name: string,
  permission: ReturnType<typeof usePermissionStore>,
): boolean {
  if (permission.failed) return true
  const code = workspaceCode(name)
  if (!code) return true
  return permission.navigation.some((entry) => entry.kind === code)
}

/** 把路由名映射回菜单编码，未列入的路由不做菜单校验。 */
function workspaceCode(name: string): WorkspaceRoute['kind'] | undefined {
  if (name.startsWith('incident')) return 'incidents'
  if (name.startsWith('knowledge')) return 'knowledge'
  if (name.startsWith('management')) return 'management'
  const known: WorkspaceRoute['kind'][] = [
    'incidents',
    'dashboard',
    'operations',
    'reliability',
    'work-orders',
  ]
  return known.find((kind) => kind === name)
}

router.afterEach(() => NProgress.done())
router.onError(() => NProgress.done())

function safeId(segment?: string) {
  try {
    const id = decodeURIComponent(segment ?? '')
    return /^[A-Za-z0-9_-]{1,120}$/.test(id) ? id : undefined
  } catch {
    return undefined
  }
}

/** 把 `#/...` 或 `/...` 形式的地址解析为强类型的工作区路由。 */
export function parseRoute(input: string): WorkspaceRoute {
  const [path, search] = input.replace(/^#/, '').replace(/^\//, '').split('?', 2)
  const [kind, slug, subpage] = (path ?? '').split('/')
  switch (kind) {
    case 'dashboard':
    case 'operations':
    case 'reliability':
      return { kind }
    case 'work-orders': {
      const query = new URLSearchParams(search)
      return {
        kind,
        mine: query.get('mine') === 'true',
        service: (query.get('service') ?? '').slice(0, 120),
        environment: (query.get('environment') ?? '').slice(0, 20),
      }
    }
    case 'management':
      return { kind, section: parseManagementSection(slug) }
    case 'knowledge':
      return { kind, id: safeId(slug) }
    default: {
      const query = new URLSearchParams(search)
      const page = Number(query.get('page'))
      return {
        kind: 'incidents',
        id: kind === 'incidents' ? safeId(slug) : undefined,
        panel: parseIncidentPanel(subpage),
        workOrderId:
          subpage === 'tickets' ? safeId(query.get('workOrder') ?? undefined) : undefined,
        filters: {
          page: Number.isInteger(page) && page >= 1 && page <= 1000000 ? page : 1,
          size: 20,
          status: (query.get('status') ?? '').slice(0, 24),
          environment: (query.get('environment') ?? '').slice(0, 20),
          service: (query.get('service') ?? '').slice(0, 120),
          severity: (query.get('severity') ?? '').slice(0, 8),
          assigneeId: (query.get('assigneeId') ?? '').slice(0, 100),
          unassigned: query.get('unassigned') === 'true',
          source: (query.get('source') ?? '').slice(0, 40),
          from: (query.get('from') ?? '').slice(0, 40),
          to: (query.get('to') ?? '').slice(0, 40),
        },
      }
    }
  }
}

/** 当前路由对应的强类型描述，供 `computed` 使用。 */
export function currentWorkspace(fullPath: string): WorkspaceRoute {
  return parseRoute(fullPath)
}

export { emptyIncidentFilters, incidentPanels, routeLocation, routePath } from './paths'
export { navigation, navigationLabel } from './navigation'
export type { NavigationEntry } from './navigation'
export type { IncidentPanel, ManagementSection, WorkspaceRoute } from './paths'
