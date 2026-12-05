import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { clearStoredToken, getStoredToken, setStoredToken } from '@/shared/api/token'

import { authApi } from './auth-api'
import type { LoginRequest, LoginResponse, RegisterRequest, UserInfo } from './types'

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(getStoredToken())
  const user = ref<UserInfo | null>(null)
  const initialized = ref(false)
  const loading = ref(false)
  let hydrationTask: Promise<void> | null = null

  const isAuthenticated = computed(() => Boolean(token.value))
  const displayName = computed(() => user.value?.nickname || user.value?.username || '读者')

  async function login(payload: LoginRequest): Promise<LoginResponse> {
    loading.value = true
    try {
      const session = await authApi.login(payload)
      token.value = session.token
      user.value = {
        userId: session.userId,
        username: session.username,
        nickname: session.nickname,
      }
      setStoredToken(session.token)
      initialized.value = true
      return session
    } finally {
      loading.value = false
    }
  }

  async function register(payload: RegisterRequest): Promise<void> {
    loading.value = true
    try {
      await authApi.register(payload)
    } finally {
      loading.value = false
    }
  }

  async function hydrate(): Promise<void> {
    if (initialized.value) {
      return
    }
    if (hydrationTask) {
      return hydrationTask
    }
    hydrationTask = (async () => {
      if (!token.value) {
        initialized.value = true
        return
      }
      try {
        user.value = await authApi.me()
      } catch {
        clearSession()
      } finally {
        initialized.value = true
        hydrationTask = null
      }
    })()
    return hydrationTask
  }

  function clearSession(): void {
    token.value = null
    user.value = null
    clearStoredToken()
  }

  function logout(): void {
    clearSession()
    initialized.value = true
  }

  return {
    token,
    user,
    initialized,
    loading,
    isAuthenticated,
    displayName,
    login,
    register,
    hydrate,
    clearSession,
    logout,
  }
})
