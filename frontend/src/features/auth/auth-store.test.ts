import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

import { authApi } from './auth-api'
import { useAuthStore } from './auth-store'

vi.mock('./auth-api', () => ({
  authApi: {
    login: vi.fn(),
    register: vi.fn(),
    me: vi.fn(),
  },
}))

describe('auth store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('persists the login session', async () => {
    vi.mocked(authApi.login).mockResolvedValue({
      token: 'jwt-token',
      userId: 9,
      username: 'reader',
      nickname: '小读',
    })
    const auth = useAuthStore()

    await auth.login({ username: 'reader', password: 'password123' })

    expect(auth.isAuthenticated).toBe(true)
    expect(auth.displayName).toBe('小读')
    expect(localStorage.getItem('readin.auth.token')).toBe('jwt-token')
  })

  it('clears an expired persisted session when hydration fails', async () => {
    localStorage.setItem('readin.auth.token', 'expired')
    vi.mocked(authApi.me).mockRejectedValue(new Error('expired'))
    const auth = useAuthStore()

    await auth.hydrate()

    expect(auth.isAuthenticated).toBe(false)
    expect(localStorage.getItem('readin.auth.token')).toBeNull()
  })
})
