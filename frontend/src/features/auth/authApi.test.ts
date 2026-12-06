import { describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import { getCurrentUser, login, register } from './authApi'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

describe('auth API', () => {
  it('uses the backend contracts and excludes public requests from session handling', async () => {
    const credentials = { username: 'reader', password: 'secret123' }
    await register({ ...credentials, nickname: 'Reader' })
    expect(apiRequest).toHaveBeenLastCalledWith({ method: 'POST', url: '/auth/register', data: { ...credentials, nickname: 'Reader' }, skipAuth: true })
    await login(credentials)
    expect(apiRequest).toHaveBeenLastCalledWith({ method: 'POST', url: '/auth/login', data: credentials, skipAuth: true })
    await getCurrentUser()
    expect(apiRequest).toHaveBeenLastCalledWith({ method: 'GET', url: '/auth/me' })
  })
})
