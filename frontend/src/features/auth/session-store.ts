import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { clearStoredToken, getStoredToken, setStoredToken } from '@/shared/api/token'

export const useSessionStore = defineStore('session', () => {
  const token = ref<string | null>(getStoredToken())
  const hasSession = computed(() => Boolean(token.value))

  function setToken(value: string): void {
    token.value = value
    setStoredToken(value)
  }

  function clear(): void {
    token.value = null
    clearStoredToken()
  }

  return {
    token,
    hasSession,
    setToken,
    clear,
  }
})
