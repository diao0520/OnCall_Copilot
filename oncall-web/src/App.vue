<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue'
import IncidentDrawer from './IncidentDrawer.vue'
import KnowledgeWorkspace from './KnowledgeWorkspace.vue'
import { ApiError, basicAuthorization, buildIncidentQuery, createApi, errorMessage } from './api'
import { formatTime, statusLabels } from './presentation'
import type { Incident, IncidentFilters, IncidentPage } from './types'

const workspaceTab = ref<'incidents' | 'knowledge'>('incidents')
const username = ref('')
const password = ref('')
const authorization = ref('')
const loginError = ref('')
const error = ref('')
const loading = ref(false)
const loggingIn = ref(false)
const incidents = ref<Incident[]>([])
const total = ref(0)
const page = ref(1)
const status = ref('')
const environment = ref('')
const service = ref('')
const applied = ref<IncidentFilters>({
  page: 1,
  size: 20,
  status: '',
  environment: '',
  service: '',
})
const selectedId = ref('')
const lastUpdated = ref('')
let request: AbortController | undefined
const pages = computed(() => Math.max(1, Math.ceil(total.value / 20)))
const openCount = computed(() => incidents.value.filter((item) => item.status === 'OPEN').length)
const investigatingCount = computed(
  () => incidents.value.filter((item) => item.status === 'INVESTIGATING').length,
)
const criticalCount = computed(
  () => incidents.value.filter((item) => item.severity === 'SEV1').length,
)

function logout(): void {
  request?.abort()
  loading.value = false
  authorization.value = ''
  password.value = ''
  incidents.value = []
  total.value = 0
  workspaceTab.value = 'incidents'
  selectedId.value = ''
  lastUpdated.value = ''
}
function handleExpired(): void {
  logout()
  loginError.value = '认证已失效，请重新登录'
}
async function login(): Promise<void> {
  if (loggingIn.value) return
  loginError.value = ''
  loggingIn.value = true
  try {
    const auth = basicAuthorization(username.value.trim(), password.value)
    const data = await createApi(auth).request<IncidentPage>('/incidents?page=1&size=20')
    authorization.value = auth
    password.value = ''
    incidents.value = data.items
    total.value = data.total
    page.value = 1
    status.value = ''
    environment.value = ''
    service.value = ''
    applied.value = { page: 1, size: 20, status: '', environment: '', service: '' }
    error.value = ''
    lastUpdated.value = new Date().toISOString()
  } catch (cause: unknown) {
    loginError.value = errorMessage(cause)
  } finally {
    loggingIn.value = false
  }
}
async function load(nextPage = page.value, applyFilters = false): Promise<void> {
  request?.abort()
  const current = new AbortController()
  request = current
  loading.value = true
  error.value = ''
  const filters = applyFilters
    ? {
        page: nextPage,
        size: 20,
        status: status.value,
        environment: environment.value,
        service: service.value,
      }
    : { ...applied.value, page: nextPage }
  try {
    const data = await createApi(authorization.value).request<IncidentPage>(
      '/incidents?' + buildIncidentQuery(filters),
      { signal: current.signal },
    )
    if (current.signal.aborted) return
    incidents.value = data.items
    total.value = data.total
    page.value = nextPage
    applied.value = filters
    lastUpdated.value = new Date().toISOString()
  } catch (cause: unknown) {
    if (current.signal.aborted) return
    if (cause instanceof ApiError && cause.status === 401) handleExpired()
    else error.value = errorMessage(cause)
  } finally {
    if (!current.signal.aborted) loading.value = false
  }
}
onUnmounted(() => request?.abort())
</script>

<template>
  <div v-if="!authorization" class="login-layout">
    <section class="login-story">
      <div class="brand">
        <span class="brand-mark">O<span></span></span><strong>OnCall<span>Copilot</span></strong>
      </div>
      <span class="eyebrow">INCIDENT RESPONSE WORKSPACE</span>
      <h1>让告警成为<br />有序的行动。</h1>
      <p>从告警接入到事件认领，让每一步处理都有依据、有记录。</p>
      <div class="flow-line">
        <span>接入告警</span><i>→</i><span>聚合事件</span><i>→</i><span>协同处置</span>
      </div>
      <small>第一阶段 · 告警与事件管理</small>
    </section>
    <main class="login-panel">
      <form class="login-card" @submit.prevent="login">
        <span class="eyebrow">欢迎回来</span>
        <h2>进入值班工作台</h2>
        <p class="muted">使用服务端配置的运维账户登录。</p>
        <label
          >用户名<input
            v-model="username"
            name="username"
            autocomplete="username"
            required
            maxlength="120"
            placeholder="请输入用户名"
        /></label>
        <label
          >密码<input
            v-model="password"
            name="password"
            type="password"
            autocomplete="current-password"
            required
            maxlength="256"
            placeholder="请输入密码"
        /></label>
        <p v-if="loginError" role="alert" class="error-message">{{ loginError }}</p>
        <button class="primary full-width" :disabled="loggingIn">
          {{ loggingIn ? '正在验证…' : '登录工作台 →' }}
        </button>
        <p class="login-footnote">凭据仅保留在当前页面内存中，刷新后需重新登录。</p>
      </form>
    </main>
  </div>
  <div v-else class="workspace">
    <aside class="sidebar">
      <div class="brand">
        <span class="brand-mark">O<span></span></span><strong>OnCall<span>Copilot</span></strong>
      </div>
      <div class="workspace-switch">
        <span class="workspace-avatar">OC</span>
        <div>运维工作空间<small>OnCall Copilot</small></div>
      </div>
      <span class="nav-label">工作台</span>
      <a href="#incidents" class="nav-item" :class="{ active: workspaceTab === 'incidents' }" :aria-current="workspaceTab === 'incidents' ? 'page' : undefined" @click.prevent="workspaceTab = 'incidents'"
        ><span class="nav-icon">▦</span> 事件管理 <span class="nav-count">{{ total }}</span></a
      >
      <a aria-label="知识库" href="#knowledge" class="nav-item" :class="{ active: workspaceTab === 'knowledge' }" @click.prevent="workspaceTab = 'knowledge'; selectedId = ''"><span class="nav-icon">▤</span> 知识库</a>
      <div class="sidebar-bottom">
        <span class="phase-dot"></span>
        <div>第一阶段<small>告警接入 · 事件管理</small></div>
      </div>
    </aside>
    <div class="main-area">
      <header class="topbar">
        <span>工作台 <i>/</i> <strong>{{ workspaceTab === 'incidents' ? '事件管理' : '知识库' }}</strong></span>
        <div class="user-menu">
          <span class="user-avatar">{{ username.slice(0, 1).toUpperCase() }}</span
          ><span>{{ username }}</span
          ><button class="text-button" @click="logout">退出</button>
        </div>
      </header>
      <nav class="mobile-workspace-nav" aria-label="工作台导航"><button :class="{ active: workspaceTab === 'incidents' }" @click="workspaceTab = 'incidents'">事件管理</button><a href="#knowledge" @click.prevent="workspaceTab = 'knowledge'; selectedId = ''">知识库</a></nav>
      <KnowledgeWorkspace v-if="workspaceTab === 'knowledge'" :authorization="authorization" :username="username" @unauthorized="handleExpired" />
      <main v-else id="incidents" class="content">
        <section class="page-heading">
          <div>
            <span class="eyebrow">INCIDENTS</span>
            <h1>事件工作台</h1>
            <p>聚合告警，明确责任，让每一次故障处理有迹可循。</p>
          </div>
          <button class="secondary refresh" :disabled="loading" @click="load()">
            <span :class="{ spinning: loading }">↻</span> {{ loading ? '刷新中…' : '刷新事件' }}
          </button>
        </section>
        <section class="stats" aria-label="事件统计">
          <article class="stat">
            <div><span>筛选结果</span><span class="stat-symbol blue">▦</span></div>
            <strong>{{ total }}</strong
            ><small>符合当前条件的全部事件</small>
          </article>
          <article class="stat">
            <div><span>待认领</span><span class="stat-symbol orange">◷</span></div>
            <strong>{{ openCount }}</strong
            ><small>当前页待确认的事件</small>
          </article>
          <article class="stat">
            <div><span>调查中</span><span class="stat-symbol blue">⌕</span></div>
            <strong>{{ investigatingCount }}</strong
            ><small>当前页正在排查的事件</small>
          </article>
          <article class="stat">
            <div><span>严重事件</span><span class="stat-symbol red">!</span></div>
            <strong>{{ criticalCount }}</strong
            ><small>当前页 SEV1 事件</small>
          </article>
        </section>
        <section class="incident-panel" :aria-busy="loading">
          <div class="panel-heading">
            <div>
              <h2>
                事件列表 <span>{{ total }}</span>
              </h2>
              <p>按最近观测时间查看和处理事件</p>
            </div>
            <span v-if="lastUpdated" class="updated"
              ><span></span> 更新于 {{ formatTime(lastUpdated) }}</span
            >
          </div>
          <form class="filters" @submit.prevent="load(1, true)">
            <label
              >事件状态<select v-model="status">
                <option value="">全部状态</option>
                <option v-for="(label, key) in statusLabels" :key="key" :value="key">
                  {{ label }}
                </option>
              </select></label
            >
            <label
              >运行环境<select v-model="environment">
                <option value="">全部环境</option>
                <option value="prod">生产 · prod</option>
                <option value="staging">预发 · staging</option>
                <option value="test">测试 · test</option>
                <option value="dev">开发 · dev</option>
              </select></label
            >
            <label class="service-filter"
              >所属服务<input v-model="service" maxlength="120" placeholder="输入服务名称"
            /></label>
            <button class="secondary" :disabled="loading">筛选事件</button>
          </form>
          <div v-if="error" class="error-banner" role="alert">
            <span>{{ error }}</span
            ><button class="text-button" @click="load()">重试</button>
          </div>
          <div v-if="loading && !incidents.length" class="empty-state" role="status">
            <span class="empty-icon spinning">◌</span>
            <h3>正在获取事件</h3>
            <p>请稍候，正在连接工作台。</p>
          </div>
          <div v-else-if="!incidents.length && !error" class="empty-state">
            <span class="empty-icon">✓</span>
            <h3>暂无符合条件的事件</h3>
            <p>新告警接入并完成聚合后，会显示在这里。</p>
            <small>你也可以调整筛选条件，再次查询。</small>
          </div>
          <div v-else-if="incidents.length" class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>事件 / 服务</th>
                  <th>严重程度</th>
                  <th>当前状态</th>
                  <th>环境</th>
                  <th>告警数</th>
                  <th>责任人</th>
                  <th>最近观测</th>
                  <th><span class="sr-only">操作</span></th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="incident in incidents" :key="incident.incidentId">
                  <td>
                    <button class="incident-link" @click="selectedId = incident.incidentId">
                      {{ incident.title }}</button
                    ><span class="cell-subline"
                      >{{ incident.service }} <i>·</i> {{ incident.incidentId.slice(0, 12) }}</span
                    >
                  </td>
                  <td>
                    <span class="severity" :class="incident.severity.toLowerCase()"
                      ><span></span>{{ incident.severity }}</span
                    >
                  </td>
                  <td>
                    <span class="status-badge" :class="incident.status.toLowerCase()">{{
                      statusLabels[incident.status] || incident.status
                    }}</span>
                  </td>
                  <td>
                    <span class="env-badge">{{ incident.environment }}</span>
                  </td>
                  <td class="number-cell">{{ incident.alertCount }}</td>
                  <td class="owner-cell">{{ incident.assigneeId || '待分配' }}</td>
                  <td class="time-cell">{{ formatTime(incident.lastObservedAt) }}</td>
                  <td>
                    <button
                      class="row-arrow"
                      :aria-label="'查看事件：' + incident.title"
                      @click="selectedId = incident.incidentId"
                    >
                      ↗
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <footer class="table-footer">
            <span>共 {{ total }} 个事件 · 每页 20 条</span>
            <div>
              <button
                class="page-button"
                :disabled="page <= 1 || loading"
                aria-label="上一页"
                @click="load(page - 1)"
              >
                ←</button
              ><span>{{ page }} / {{ pages }}</span
              ><button
                class="page-button"
                :disabled="page >= pages || loading"
                aria-label="下一页"
                @click="load(page + 1)"
              >
                →
              </button>
            </div>
          </footer>
        </section>
        <p class="workspace-note">告警恢复信号会被记录；事件关闭须以恢复验证及人工确认为依据。</p>
      </main>
      <footer class="app-footer"><span>OnCall Copilot</span><span>告警 → 事件 → 处置</span></footer>
    </div>
    <IncidentDrawer
      v-if="selectedId"
      :incident-id="selectedId"
      :authorization="authorization"
      @close="selectedId = ''"
      @updated="load()"
      @expired="handleExpired"
    />
  </div>
</template>

<style scoped>
.mobile-workspace-nav {display:none;}
@media(max-width:760px){.mobile-workspace-nav{display:flex;gap:12px;padding:12px 20px;border-bottom:1px solid #e1e7f1;background:white;align-items:center}.mobile-workspace-nav a{color:#315cc9;text-decoration:none}.mobile-workspace-nav button{background:none;border:0;color:#315cc9;padding:6px 0}.mobile-workspace-nav .active{font-weight:700}}
</style>
