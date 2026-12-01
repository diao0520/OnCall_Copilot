import { ApiError, createApi } from '@/api/client'

export interface LoginSession {
  accessToken: string
  expiresAt: string
}

export async function loginSession(username: string, password: string): Promise<string> {
  const session = await createApi('').request<LoginSession>('/auth/login', {
    method: 'POST',
    body: JSON.stringify({ username: username.trim(), password }),
  })
  if (
    !session ||
    typeof session.accessToken !== 'string' ||
    !session.accessToken.trim() ||
    /\s/.test(session.accessToken)
  )
    throw new ApiError(200, 'INVALID_RESPONSE', '登录服务未返回有效会话，请重试')
  return 'Bearer ' + session.accessToken
}
