import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { ApiError } from '@/shared/api/api-error'
import { clearStoredToken, getStoredToken, replaceStoredToken, setStoredToken } from '@/shared/api/token'
import { getCurrentUser, renewLogin, type LoginResponse, type UserInfo } from './authApi'

export const useSessionStore = defineStore('session', () => {
  const token = ref<string | null>(getStoredToken())
  const user = ref<UserInfo | null>(null)
  const restoring = ref(false)
  const restoreError = ref('')
  const hasSession = computed(() => Boolean(token.value && user.value))
  let generation = 0
  let pending: Promise<void> | null = null
  let renewing = false
  let finalWindow = false
  let lastActivity = Date.now()
  let returnTo: { owner: number; path: string } | null = null

  function markActivity() {
    lastActivity = Date.now()
  }

  function expire(path: string) {
    const owner = user.value?.userId
    clear()
    if (owner && path.startsWith('/') && !path.startsWith('//')) returnTo = { owner, path }
  }

  function afterLogin() {
    const target = returnTo
    returnTo = null
    return target && target.owner === user.value?.userId ? target.path : '/'
  }

  async function renewIfDue() {
    if (document.visibilityState === 'hidden' || Date.now() - lastActivity >= 10 * 60_000) return
    const previous = token.value
    if (!previous || !user.value || renewing || finalWindow) return
    const version = generation
    try {
      // These timestamps only schedule the request. The server checks the active login.
      const body = previous.split('.')[1]
      if (!body) return
      const { exp, iat } = JSON.parse(atob(body.replace(/-/g, '+').replace(/_/g, '/')))
      const remaining = exp * 1000 - Date.now()
      if (!Number.isFinite(remaining) || remaining <= 0 || remaining > Math.min(300000, (exp - iat) * 250)) return
      renewing = true
      const next = await renewLogin()
      if (version !== generation || token.value !== previous) return
      if (!next) finalWindow = true
      else {
        replaceStoredToken(previous, next)
        token.value = next
      }
    } catch {
      // A transient outage does not discard an active login or replay user requests.
    } finally {
      renewing = false
    }
  }

  function start(response: LoginResponse, remember: boolean): void {
    markActivity()
    finalWindow = false
    generation++
    pending = null
    restoring.value = false
    restoreError.value = ''
    setStoredToken(response.token, remember)
    token.value = response.token
    user.value = { userId: response.userId, username: response.username, nickname: response.nickname }
  }

  function clear(): void {
    returnTo = null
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

  return { token, user, restoring, restoreError, hasSession, start, restore, clear, markActivity, renewIfDue, expire, afterLogin }
})
