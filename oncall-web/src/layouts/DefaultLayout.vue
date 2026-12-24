<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Bell, DataBoard, Expand, Fold, Message, Reading, Setting, Tickets, TrendCharts } from '@element-plus/icons-vue'
import { storeToRefs } from 'pinia'
import { useWindowSize } from '@vueuse/core'
import { useRoute, useRouter } from 'vue-router'
import { parseManagementSection, routeLocation } from '@/router'
import type { ManagementSection, WorkspaceRoute } from '@/router'
import { useAuthStore } from '@/stores/auth'
import { usePermissionStore } from '@/stores/permission'
import { useSessionStore } from '@/stores/session'
import { useIncidentStore } from '@/stores/incidents'
import AppBrand from '@/components/AppBrand.vue'
import ThemeToggle from '@/components/ThemeToggle.vue'

const route = useRoute()
const router = useRouter()

const session = useSessionStore()
const { authorization, username } = storeToRefs(session)
const incidentStore = useIncidentStore()
const { applied } = storeToRefs(incidentStore)
const auth = useAuthStore()

/** 侧边栏由 RBAC 菜单驱动：登录后取回的 MENU 节点就是导航本身。 */
const permission = usePermissionStore()
const { navigation } = storeToRefs(permission)
const workspaceIcons = {
  incidents: Bell,
  dashboard: DataBoard,
  knowledge: Reading,
  management: Setting,
  operations: TrendCharts,
  'work-orders': Tickets,
  reliability: Message,
} satisfies Record<WorkspaceRoute['kind'], unknown>

/** 当前激活的一级工作区，用于高亮导航与面包屑。 */
const workspaceTab = computed<WorkspaceRoute['kind']>(() => {
  const name = String(route.name ?? '')
  if (name.startsWith('knowledge')) return 'knowledge'
  if (name.startsWith('management')) return 'management'
  if (name.startsWith('incident')) return 'incidents'
  return (route.name as WorkspaceRoute['kind']) ?? 'incidents'
})

function navigationLabel(kind: WorkspaceRoute['kind']): string {
  return navigation.value.find((entry) => entry.kind === kind)?.label ?? ''
}

/** 侧边栏折叠（若依式汉堡按钮控制），窄屏自动收起。 */
const collapsed = ref(false)
const { width: viewportWidth } = useWindowSize()
const compact = computed(() => viewportWidth.value <= 900)

/** 已打开的工作区标签页，按打开顺序排列。 */
const visited = ref<WorkspaceRoute['kind'][]>([workspaceTab.value])
const tabs = computed(() =>
  visited.value
    .map((kind) => navigation.value.find((entry) => entry.kind === kind))
    .filter((entry): entry is (typeof navigation.value)[number] => !!entry),
)

function rememberTab(kind: WorkspaceRoute['kind']): void {
  if (!visited.value.includes(kind)) visited.value = [...visited.value, kind]
}

function closeTab(kind: WorkspaceRoute['kind']): void {
  if (visited.value.length <= 1) return
  const index = visited.value.indexOf(kind)
  visited.value = visited.value.filter((item) => item !== kind)
  if (workspaceTab.value !== kind) return
  openWorkspace(visited.value[Math.min(index, visited.value.length - 1)])
}

function openWorkspace(kind: WorkspaceRoute['kind']): void {
  rememberTab(kind)
  if (kind === 'incidents') {
    void router.push(routeLocation({ kind, panel: 'timeline', filters: applied.value }))
  } else if (kind === 'management') {
    void router.push(routeLocation({ kind, section: 'users' }))
  } else {
    void router.push(routeLocation({ kind }))
  }
}

/** 事件页自带筛选与抽屉状态，切换面板时不能重建组件。 */
const componentKey = computed(() =>
  String(route.name ?? '').startsWith('incident') ? undefined : route.fullPath,
)

/** 把地址栏参数翻译成各工作区视图声明的 props。 */
const workspaceProps = computed(() => {
  const name = String(route.name ?? '')
  const token = authorization.value
  if (name.startsWith('knowledge')) {
    return {
      authorization: token,
      username: username.value,
      documentId: (route.params.id as string | undefined) || undefined,
    }
  }
  if (name.startsWith('management')) {
    return { authorization: token, section: parseManagementSection(route.params.section) }
  }
  if (name === 'dashboard') return { authorization: token, overview: true }
  if (name === 'operations') return { authorization: token, overview: false }
  if (name === 'work-orders') {
    return {
      authorization: token,
      mine: route.query.mine === 'true',
      service: (route.query.service as string | undefined) || undefined,
      environment: (route.query.environment as string | undefined) || undefined,
    }
  }
  return { authorization: token }
})

function openDocument(id?: string): void {
  void router.push(routeLocation({ kind: 'knowledge', id }))
}

function openSection(section: ManagementSection): void {
  void router.push(routeLocation({ kind: 'management', section }))
}

function openIncidentList(filters: typeof applied.value): void {
  void router.push(routeLocation({ kind: 'incidents', panel: 'timeline', filters }))
}

async function signOut(): Promise<void> {
  await auth.logout()
  await router.replace({ name: 'login' })
}

async function onUnauthorized(): Promise<void> {
  auth.handleExpired()
  await router.replace({ name: 'login' })
}

watch(
  () => route.fullPath,
  () => rememberTab(workspaceTab.value),
  { immediate: true },
)
</script>

<template>
  <div class="app-wrapper" :class="{ 'is-collapsed': collapsed || compact }">
    <aside class="sidebar" :class="{ 'is-collapsed': collapsed || compact }">
      <AppBrand />
      <nav id="workspace-sidebar-nav" class="sidebar-nav" aria-label="工作台导航">
        <a
          v-for="entry in navigation"
          :key="entry.kind"
          :href="'#/' + entry.kind"
          :aria-label="entry.label"
          :title="entry.label"
          class="nav-item"
          :class="{ active: workspaceTab === entry.kind }"
          :aria-current="workspaceTab === entry.kind ? 'page' : undefined"
          @click.prevent="openWorkspace(entry.kind)"
        >
          <component :is="workspaceIcons[entry.kind]" class="nav-icon" aria-hidden="true" />
          <span class="nav-link-label">{{ entry.label }}</span>
        </a>
      </nav>
    </aside>
    <div class="main-container">
      <header class="topbar">
        <div class="topbar-left">
          <button
            v-if="!compact"
            type="button"
            class="icon-button"
            :aria-label="collapsed ? '展开侧边栏' : '收起侧边栏'"
            :aria-expanded="!collapsed"
            aria-controls="workspace-sidebar-nav"
            @click="collapsed = !collapsed"
          >
            <Expand v-if="collapsed" aria-hidden="true" />
            <Fold v-else aria-hidden="true" />
          </button>
          <span class="breadcrumb">
            <span>工作台</span><i aria-hidden="true">/</i>
            <strong>{{ navigationLabel(workspaceTab) }}</strong>
          </span>
        </div>
        <div class="user-menu">
          <ThemeToggle />
          <span class="user-name" :title="username">{{ username }}</span>
          <el-button text @click="signOut">退出</el-button>
        </div>
      </header>
      <nav class="tags-view" aria-label="已打开的工作区">
        <span
          v-for="tab in tabs"
          :key="tab.kind"
          class="tags-view__item"
          :class="{ 'is-active': workspaceTab === tab.kind }"
        >
          <button
            class="tags-view__link"
            type="button"
            :aria-current="workspaceTab === tab.kind ? 'page' : undefined"
            @click="openWorkspace(tab.kind)"
          >
            {{ tab.label }}
          </button>
          <button
            v-if="tabs.length > 1"
            type="button"
            class="tags-view__close"
            :aria-label="'关闭 ' + tab.label"
            @click.stop="closeTab(tab.kind)"
          >
            ×
          </button>
        </span>
      </nav>
      <nav class="mobile-workspace-nav" aria-label="工作台导航">
        <a
          v-for="entry in navigation"
          :key="entry.kind"
          :href="'#/' + entry.kind"
          :class="{ active: workspaceTab === entry.kind }"
          :aria-current="workspaceTab === entry.kind ? 'page' : undefined"
          @click.prevent="openWorkspace(entry.kind)"
          >{{ entry.label }}</a
        >
      </nav>
      <div class="app-main">
        <router-view v-slot="{ Component }">
          <component
            :is="Component"
            :key="componentKey"
            v-bind="workspaceProps"
            @unauthorized="onUnauthorized"
            @select-document="openDocument"
            @select-section="openSection"
            @open-incidents="openIncidentList"
          />
        </router-view>
      </div>
    </div>
  </div>
</template>
