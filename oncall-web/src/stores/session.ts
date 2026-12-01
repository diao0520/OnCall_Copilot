import { defineStore } from 'pinia'
import { ref } from 'vue'

/**
 * 会话令牌只保留在内存中：刷新页面后必须重新登录，
 * 这样 URL 与本地存储里都不会出现令牌（e2e 对此有断言）。
 */
export const useSessionStore = defineStore('session', () => {
  const authorization = ref('')
  const username = ref('')
  const loginError = ref('')
  const loggingIn = ref(false)

  function setSession(token: string, name: string): void {
    authorization.value = token
    username.value = name
  }

  function clearSession(): void {
    authorization.value = ''
    username.value = ''
  }

  return { authorization, username, loginError, loggingIn, setSession, clearSession }
})
