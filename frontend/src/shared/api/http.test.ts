import { afterEach, describe, expect, it, vi } from 'vitest'
import { AxiosError } from 'axios'
import { createPinia, setActivePinia } from 'pinia'

import { apiRequest, http, setAuthTokenProvider, setUnauthorizedHandler } from './http'
import { getStoredToken } from './token'
import { ApiError } from './api-error'
import { useSessionStore } from '@/features/auth/session-store'

const defaultAdapter = http.defaults.adapter
afterEach(() => {
  http.defaults.adapter = defaultAdapter
  setAuthTokenProvider(getStoredToken)
  setUnauthorizedHandler(null)
})

describe('apiRequest', () => {
  it('localizes messages without breaking domain conflict detection', () => {
    const error = new ApiError('An active plan already exists', 409)
    expect(error.message).toBe('An active plan already exists')
    expect(error.userMessage).toContain('已存在')
    expect(new ApiError('Book not found', 404).userMessage).toContain('不存在')
    expect(new ApiError('服务维护中', 503).userMessage).toBe('服务维护中')
  })

  it('unwraps Result data', async () => {
    http.defaults.adapter = async (config) => ({
      data: { code: 200, message: 'ok', data: { id: 7 } },
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
    })

    await expect(apiRequest<{ id: number }>({ url: '/books' })).resolves.toEqual({ id: 7 })
  })

  it('throws a typed application error', async () => {
    http.defaults.adapter = async (config) => ({
      data: { code: 409, message: 'duplicate', data: null },
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
    })

    await expect(apiRequest({ url: '/books' })).rejects.toMatchObject({
      code: 409,
      message: 'duplicate',
    })
  })

  it('injects the current in-memory token, except on public requests', async () => {
    setAuthTokenProvider(() => 'memory-token')
    const headers: unknown[] = []
    http.defaults.adapter = async (config) => {
      headers.push(config.headers.Authorization)
      return { data: { code: 200, data: null }, status: 200, statusText: 'OK', headers: {}, config }
    }
    await apiRequest({ url: '/auth/me' })
    await apiRequest({ url: '/auth/login', skipAuth: true })
    expect(headers).toEqual(['Bearer memory-token', undefined])
  })

  it('clears a session only once for concurrent unauthorized responses', async () => {
    let token: string | null = 'expired'
    setAuthTokenProvider(() => token)
    const handler = vi.fn(() => { token = null })
    setUnauthorizedHandler(handler)
    http.defaults.adapter = async (config) => {
      throw new AxiosError('Unauthorized', 'ERR_BAD_REQUEST', config, null, {
        data: { code: 401, message: 'Unauthorized' }, status: 401, statusText: 'Unauthorized', headers: {}, config,
      })
    }
    await Promise.allSettled([apiRequest({ url: '/auth/me' }), apiRequest({ url: '/books' })])
    expect(handler).toHaveBeenCalledTimes(1)
  })

  it('clears persisted session state when an authenticated request returns 401', async () => {
    setActivePinia(createPinia())
    const session = useSessionStore()
    session.start({ token: 'expired-token', userId: 1, username: 'reader', nickname: null }, true)
    setAuthTokenProvider(() => session.token)
    setUnauthorizedHandler(() => session.clear())
    http.defaults.adapter = async (config) => {
      throw new AxiosError('Unauthorized', 'ERR_BAD_REQUEST', config, null, {
        data: { code: 401, message: 'Unauthorized' },
        status: 401,
        statusText: 'Unauthorized',
        headers: {},
        config,
      })
    }

    await expect(apiRequest({ url: '/auth/me' })).rejects.toMatchObject({ code: 401 })

    expect(session.token).toBeNull()
    expect(session.user).toBeNull()
    expect(session.hasSession).toBe(false)
    expect(localStorage.getItem('readin.auth.token')).toBeNull()
  })

  it('does not log out on a public login failure', async () => {
    setAuthTokenProvider(() => 'current')
    const handler = vi.fn()
    setUnauthorizedHandler(handler)
    http.defaults.adapter = async (config) => {
      throw new AxiosError('Unauthorized', 'ERR_BAD_REQUEST', config, null, {
        data: { code: 401, message: 'Invalid credentials' }, status: 401, statusText: 'Unauthorized', headers: {}, config,
      })
    }
    await expect(apiRequest({ url: '/auth/login', skipAuth: true })).rejects.toMatchObject({ message: 'Invalid credentials' })
    expect(handler).not.toHaveBeenCalled()
  })

  it('ignores stale unauthorized responses from a previous login', async () => {
    let token = 'old'
    setAuthTokenProvider(() => token)
    const handler = vi.fn()
    setUnauthorizedHandler(handler)
    http.defaults.adapter = async (config) => {
      token = 'new'
      return { data: { code: 401, message: 'expired' }, status: 200, statusText: 'OK', headers: {}, config }
    }
    await expect(apiRequest({ url: '/books' })).rejects.toMatchObject({ code: 401 })
    expect(handler).not.toHaveBeenCalled()
  })
})
