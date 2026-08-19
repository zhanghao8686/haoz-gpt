import { ref } from 'vue'
import { defineStore } from 'pinia'
import {
  advanceAuthorizationEpoch,
  ApiError,
  apiErrorMessage,
  apiRequest,
} from '../api'

export interface SessionUser {
  id: string | number
  username: string
  displayName?: string
}

interface SessionResponse {
  authenticated: true
  user: SessionUser
}

export type SessionStatus = 'checking' | 'authenticated' | 'unauthenticated' | 'error'

export const useSessionStore = defineStore('session', () => {
  const status = ref<SessionStatus>('checking')
  const user = ref<SessionUser>()
  const errorMessage = ref('')
  let sessionRevision = 0
  let sessionCheckPromise: Promise<void> | undefined

  /**
   * 清除当前会话并切换到未登录状态。
   */
  function clearSession(): void {
    sessionRevision += 1
    advanceAuthorizationEpoch()
    user.value = undefined
    status.value = 'unauthenticated'
  }

  /**
   * 查询当前管理员会话。
   */
  function checkSession(): Promise<void> {
    if (sessionCheckPromise) {
      return sessionCheckPromise
    }
    sessionCheckPromise = executeSessionCheck().finally(() => {
      sessionCheckPromise = undefined
    })
    return sessionCheckPromise
  }

  /**
   * 执行一次真实的管理员会话检查。
   */
  async function executeSessionCheck(): Promise<void> {
    const checkRevision = sessionRevision
    status.value = 'checking'
    errorMessage.value = ''
    try {
      const session = await apiRequest<SessionResponse>('/api/admin/v1/auth/session')
      if (checkRevision !== sessionRevision) {
        return
      }
      user.value = session.user
      status.value = 'authenticated'
    } catch (error) {
      if (checkRevision !== sessionRevision) {
        return
      }
      if (error instanceof ApiError && error.status === 401) {
        clearSession()
        return
      }
      errorMessage.value = apiErrorMessage(error, '无法连接服务，请稍后重试')
      status.value = 'error'
    }
  }

  /**
   * 使用管理员凭证登录。
   *
   * @param username 用户名
   * @param password 密码
   */
  async function login(username: string, password: string): Promise<void> {
    const session = await apiRequest<SessionResponse>('/api/admin/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    })
    sessionRevision += 1
    advanceAuthorizationEpoch()
    user.value = session.user
    status.value = 'authenticated'
  }

  /**
   * 退出当前管理员会话。
   */
  async function logout(): Promise<void> {
    await apiRequest<void>('/api/admin/v1/auth/logout', { method: 'POST' })
    clearSession()
  }

  /**
   * 同步当前会话中的管理员展示名。
   *
   * @param displayName 新展示名
   */
  function updateDisplayName(displayName: string): void {
    if (user.value) {
      user.value = {
        ...user.value,
        displayName,
      }
    }
  }

  return {
    status,
    user,
    errorMessage,
    checkSession,
    login,
    logout,
    clearSession,
    updateDisplayName,
  }
})
