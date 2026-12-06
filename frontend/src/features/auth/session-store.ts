import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { ApiError } from '@/shared/api/api-error'
import { clearStoredToken, getStoredToken, setStoredToken } from '@/shared/api/token'
import { getCurrentUser, type LoginResponse, type UserInfo } from './authApi'

export const useSessionStore = defineStore('session', () => {
  const token = ref<string | null>(getStoredToken())
  const user = ref<UserInfo | null>(null)
  const restoring = ref(false)
  const restoreError = ref('')
  const hasSession = computed(() => Boolean(token.value && user.value))
  let generation = 0
  let pending: Promise<void> | null = null

  function start(response: LoginResponse, remember: boolean): void {
    generation++
    pending = null
    restoring.value = false
    restoreError.value = ''
    setStoredToken(response.token, remember)
    token.value = response.token
    user.value = { userId: response.userId, username: response.username, nickname: response.nickname }
  }

  function clear(): void {
    generation++
    pending = null
    restoring.value = false
    restoreError.value = ''
    token.value = null
    user.value = null
    clearStoredToken()
  }

  function restore(): Promise<void> {
    if (!token.value || user.value) return Promise.resolve()
    if (pending) return pending

    const currentGeneration = generation
    restoring.value = true
    restoreError.value = ''
    pending = (async () => {
      try {
        const restored = await getCurrentUser()
        // A late /me response must not resurrect a signed-out or replaced session.
        if (generation === currentGeneration) user.value = restored
      } catch (error) {
        if (generation !== currentGeneration) return
        if (error instanceof ApiError && (error.status === 401 || error.code === 401)) {
          clear()
          return
        }
        restoreError.value = '暂时无法验证登录状态，请重试'
        throw error
      } finally {
        if (generation === currentGeneration) {
          restoring.value = false
          pending = null
        }
      }
    })()
    return pending
  }

  return { token, user, restoring, restoreError, hasSession, start, restore, clear }
})
