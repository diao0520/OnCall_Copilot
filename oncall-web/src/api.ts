import type { IncidentFilters } from './types'
export class ApiError extends Error {
  constructor(
    public readonly status: number,
    public readonly code: string,
    message: string,
    public readonly requestId?: string,
  ) {
    super(message)
    this.name = 'ApiError'
  }
}
export function basicAuthorization(username: string, password: string): string {
  if (username.includes(':')) throw new Error('用户名不能包含冒号')
  const bytes = new TextEncoder().encode(username + ':' + password)
  return 'Basic ' + btoa(Array.from(bytes, (byte) => String.fromCharCode(byte)).join(''))
}
export function buildIncidentQuery(filters: IncidentFilters): string {
  const query = new URLSearchParams({ page: String(filters.page), size: String(filters.size) })
  for (const key of ['status', 'environment', 'service'] as const) {
    const value = filters[key].trim()
    if (value) query.set(key, value)
  }
  return query.toString()
}
interface ApiClient {
  request<T>(path: string, options?: RequestInit): Promise<T>
}
export function createApi(authorization: string): ApiClient {
  return {
    async request<T>(path: string, options: RequestInit = {}): Promise<T> {
      const headers = new Headers(options.headers)
      headers.set('Authorization', authorization)
      headers.set('Accept', 'application/json')
      if (!['GET', 'HEAD', 'OPTIONS'].includes((options.method || 'GET').toUpperCase())) {
        headers.set('X-OnCall-Client', 'web')
      }
      if (options.body) headers.set('Content-Type', 'application/json')
      let response: Response
      try {
        const timeout = AbortSignal.timeout(15000)
        const signal = options.signal ? AbortSignal.any([options.signal, timeout]) : timeout
        response = await fetch('/api/v1' + path, {
          ...options,
          headers,
          signal,
          credentials: 'omit',
          cache: 'no-store',
        })
      } catch (error: unknown) {
        if (options.signal?.aborted) throw error
        throw new ApiError(0, 'NETWORK_ERROR', '无法连接服务，请检查后端是否启动后重试')
      }
      let payload: unknown
      try {
        payload = await response.json()
      } catch {
        payload = null
      }
      const body =
        payload && typeof payload === 'object' ? (payload as Record<string, unknown>) : {}
      if (!response.ok) {
        const fallback =
          response.status === 401
            ? '认证已失效，请重新登录'
            : response.status === 403
              ? '当前账户没有该操作权限'
              : '服务暂时不可用，请稍后重试'
        throw new ApiError(
          response.status,
          typeof body.code === 'string' ? body.code : 'HTTP_ERROR',
          typeof body.message === 'string' ? body.message : fallback,
          typeof body.requestId === 'string' ? body.requestId : undefined,
        )
      }
      if (!('data' in body))
        throw new ApiError(response.status, 'INVALID_RESPONSE', '服务返回的数据格式不正确')
      return body.data as T
    },
  }
}
export function errorMessage(error: unknown): string {
  if (error instanceof ApiError && error.requestId)
    return error.message + '（请求编号：' + error.requestId + '）'
  return error instanceof Error ? error.message : '操作失败，请稍后重试'
}
