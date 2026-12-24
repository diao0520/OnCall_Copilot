import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import type { Incident, IncidentFilters, IncidentPage } from '@/types'
import { ApiError, buildIncidentQuery, createApi, errorMessage } from '@/api/client'
import { emptyIncidentFilters } from '@/router/paths'
import { useSessionStore } from './session'

export const useIncidentStore = defineStore('incidents', () => {
  const session = useSessionStore()

  const error = ref('')
  const loading = ref(false)
  const incidents = ref<Incident[]>([])
  const total = ref(0)
  const page = ref(1)
  const lastUpdated = ref('')

  const openCount = computed(() => incidents.value.filter((item) => item.status === 'OPEN').length)
  const investigatingCount = computed(
    () => incidents.value.filter((item) => item.status === 'INVESTIGATING').length,
  )
  const criticalCount = computed(
    () => incidents.value.filter((item) => item.severity === 'SEV1').length,
  )

  /** 表单里正在编辑的筛选条件。 */
  const filters = ref<IncidentFilters>({ ...emptyIncidentFilters })
  /** 最近一次真正发往服务端的筛选条件。 */
  const applied = ref<IncidentFilters>({ ...emptyIncidentFilters })

  let request: AbortController | undefined
  let onUnauthorized: () => void = () => {}

  /** 由入口注册：会话失效时回到登录页。避免 store 直接依赖路由造成循环引用。 */
  function setUnauthorizedHandler(handler: () => void): void {
    onUnauthorized = handler
  }

  function applyFilters(next: IncidentFilters): void {
    filters.value = { ...next }
    applied.value = { ...next }
    page.value = next.page
  }

  function resetList(): void {
    request?.abort()
    loading.value = false
    incidents.value = []
    total.value = 0
    lastUpdated.value = ''
  }

  /**
   * 拉取事件列表。
   * `applyForm` 为真时读取表单里的最新输入，否则沿用已生效的筛选条件（翻页、刷新）。
   */
  async function load(nextPage = page.value, applyForm = false): Promise<void> {
    request?.abort()
    const current = new AbortController()
    request = current
    loading.value = true
    error.value = ''
    const next: IncidentFilters = applyForm
      ? {
          page: nextPage,
          size: 20,
          status: filters.value.status,
          environment: filters.value.environment,
          service: filters.value.service,
          severity: filters.value.severity,
          assigneeId: filters.value.assigneeId,
          unassigned: filters.value.unassigned,
          source: filters.value.source,
          from: filters.value.from,
          to: filters.value.to,
        }
      : { ...applied.value, page: nextPage }
    try {
      const data = await createApi(session.authorization).request<IncidentPage>(
        '/incidents?' + buildIncidentQuery(next),
        { signal: current.signal },
      )
      if (current.signal.aborted) return
      incidents.value = data.items
      total.value = data.total
      page.value = nextPage
      applied.value = next
      filters.value = { ...next }
      lastUpdated.value = new Date().toISOString()
    } catch (cause: unknown) {
      if (current.signal.aborted) return
      if (cause instanceof ApiError && cause.status === 401) onUnauthorized()
      else error.value = errorMessage(cause)
    } finally {
      if (!current.signal.aborted) loading.value = false
    }
  }

  /** 进入事件页时按地址栏里的筛选条件加载。 */
  async function loadFromFilters(next: IncidentFilters): Promise<void> {
    applyFilters(next)
    await load(next.page)
  }

  return {
    error,
    loading,
    incidents,
    total,
    page,
    lastUpdated,
    openCount,
    investigatingCount,
    criticalCount,
    filters,
    applied,
    setUnauthorizedHandler,
    applyFilters,
    resetList,
    load,
    loadFromFilters,
  }
})
