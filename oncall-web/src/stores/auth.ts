import { defineStore } from 'pinia'
import { ApiError, createApi, errorMessage } from '@/api/client'
import { loginSession } from '@/api/auth'
import { useSessionStore } from './session'
import { useIncidentStore } from './incidents'
import { usePermissionStore } from './permission'

export const useAuthStore = defineStore('auth', () => {
  const session = useSessionStore()
  const incidentStore = useIncidentStore()
  const permission = usePermissionStore()

  /** 任何接口返回 401 时统一清除会话并回到登录页。 */
  function handleExpired(): void {
    session.clearSession()
    incidentStore.resetList()
    permission.reset()
    session.loginError = '认证已失效，请重新登录'
  }

  async function login(name: string, password: string): Promise<boolean> {
    if (session.loggingIn) return false
    session.loginError = ''
    session.loggingIn = true
    try {
      const token = await loginSession(name, password)
      session.setSession(token, name.trim())
      // 登录成功即拉取导航与按钮权限；失败由 store 内部兜底为静态导航。
      await permission.load(token)
      return true
    } catch (cause: unknown) {
      session.loginError = errorMessage(cause)
      return false
    } finally {
      session.loggingIn = false
    }
  }

  async function logout(): Promise<void> {
    const token = session.authorization
    session.clearSession()
    incidentStore.resetList()
    permission.reset()
    if (!token) return
    try {
      await createApi(token).request('/auth/logout', { method: 'POST' })
    } catch (cause: unknown) {
      // 会话已在本地清除，服务端撤销失败不阻塞退出；401 视为已失效。
      if (!(cause instanceof ApiError && cause.status === 401)) {
        console.warn('退出登录时撤销会话失败：' + errorMessage(cause))
      }
    }
  }

  return { handleExpired, login, logout }
})
