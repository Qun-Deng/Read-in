import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { ApiError } from '@/shared/api/api-error'
import { getCurrentUser } from '@/features/auth/authApi'
import { useSessionStore } from '@/features/auth/session-store'
import { installAuthGuard } from './auth-guard'

vi.mock('@/features/auth/authApi', () => ({ getCurrentUser: vi.fn() }))

function setup() {
  const pinia = createPinia()
  const component = { template: '<div />' }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'home', component, meta: { requiresAuth: true } },
      { path: '/login', name: 'login', component },
      { path: '/session-recovery', name: 'session-recovery', component },
    ],
  })
  installAuthGuard(router, pinia)
  return { router, session: useSessionStore(pinia) }
}

describe('auth guard', () => {
  beforeEach(() => vi.resetAllMocks())

  it('redirects unauthenticated visitors without calling /me', async () => {
    const { router } = setup()
    await router.push('/')
    expect(router.currentRoute.value.path).toBe('/login')
    expect(getCurrentUser).not.toHaveBeenCalled()
  })

  it('restores identity before redirecting a logged-in visitor away from login', async () => {
    sessionStorage.setItem('readin.auth.token', 'valid')
    vi.mocked(getCurrentUser).mockResolvedValue({ userId: 1, username: 'reader', nickname: null })
    const { router } = setup()
    await router.push('/login')
    expect(router.currentRoute.value.path).toBe('/')
    expect(getCurrentUser).toHaveBeenCalledTimes(1)
  })

  it('sends an expired token to login without looping', async () => {
    localStorage.setItem('readin.auth.token', 'expired')
    vi.mocked(getCurrentUser).mockRejectedValue(new ApiError('Unauthorized', 401, 401))
    const { router } = setup()
    await router.push('/')
    expect(router.currentRoute.value.path).toBe('/login')
    expect(getCurrentUser).toHaveBeenCalledTimes(1)
  })

  it('blocks protected content during a recoverable outage', async () => {
    localStorage.setItem('readin.auth.token', 'valid')
    vi.mocked(getCurrentUser).mockRejectedValue(new ApiError('offline', 0))
    const { router, session } = setup()
    await router.push('/')
    expect(router.currentRoute.value.path).toBe('/session-recovery')
    expect(session.token).toBe('valid')
    expect(getCurrentUser).toHaveBeenCalledTimes(1)
  })
})
