import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

import { ApiError } from '@/shared/api/api-error'
import { getCurrentUser, renewLogin } from './authApi'
import { useSessionStore } from './session-store'

vi.mock('./authApi', () => ({ getCurrentUser: vi.fn(), renewLogin: vi.fn() }))
const user = { userId: 1, username: 'reader', nickname: null }
const response = { ...user, token: 'jwt-token' }
const key = 'readin.auth.token'

describe('session store', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    setActivePinia(createPinia())
  })

  it.each([true, false])('persists only to the selected storage (%s)', (remember) => {
    localStorage.setItem(key, 'old-local')
    sessionStorage.setItem(key, 'old-session')
    const session = useSessionStore()
    session.start(response, remember)
    expect(session.hasSession).toBe(true)
    expect(session.user).toEqual(user)
    expect((remember ? localStorage : sessionStorage).getItem(key)).toBe('jwt-token')
    expect((remember ? sessionStorage : localStorage).getItem(key)).toBeNull()
    session.clear()
    expect(session.hasSession).toBe(false)
    expect(session.user).toBeNull()
    expect(localStorage.getItem(key)).toBeNull()
    expect(sessionStorage.getItem(key)).toBeNull()
  })

  it('renews once and keeps the selected persistence mode', async () => {
    const session = useSessionStore()
    const now = Math.floor(Date.now() / 1000)
    const token = 'test.' + btoa(JSON.stringify({ exp: now + 60, iat: now - 3540 })) + '.test'
    session.start({ ...response, token }, false)
    vi.mocked(renewLogin).mockResolvedValue('renewed')
    await Promise.all([session.renewIfDue(), session.renewIfDue()])
    expect(renewLogin).toHaveBeenCalledTimes(1)
    expect(sessionStorage.getItem(key)).toBe('renewed')
    expect(localStorage.getItem(key)).toBeNull()
  })

  it('returns only the same reader to the interrupted page', () => {
    const session = useSessionStore()
    session.start(response, false)
    session.expire('/read/7')
    session.start(response, false)
    expect(session.afterLogin()).toBe('/read/7')
    session.expire('/read/7')
    session.start({ ...response, userId: 2 }, false)
    expect(session.afterLogin()).toBe('/')
  })

  it('restores a stored session once even with concurrent callers', async () => {
    sessionStorage.setItem(key, 'jwt-token')
    vi.mocked(getCurrentUser).mockResolvedValue(user)
    const session = useSessionStore()
    expect(session.hasSession).toBe(false)
    await Promise.all([session.restore(), session.restore(), session.restore()])
    expect(getCurrentUser).toHaveBeenCalledTimes(1)
    expect(session.user).toEqual(user)
    await session.restore()
    expect(getCurrentUser).toHaveBeenCalledTimes(1)
  })

  it('clears expired sessions', async () => {
    localStorage.setItem(key, 'expired')
    vi.mocked(getCurrentUser).mockRejectedValue(new ApiError('Unauthorized', 401, 401))
    const session = useSessionStore()
    await session.restore()
    expect(session.token).toBeNull()
    expect(localStorage.getItem(key)).toBeNull()
  })

  it('preserves the token after a network error and permits retry', async () => {
    localStorage.setItem(key, 'jwt-token')
    vi.mocked(getCurrentUser).mockRejectedValueOnce(new ApiError('offline', 0)).mockResolvedValueOnce(user)
    const session = useSessionStore()
    await expect(session.restore()).rejects.toThrow('offline')
    expect(session.token).toBe('jwt-token')
    expect(session.user).toBeNull()
    expect(session.restoreError).not.toBe('')
    await session.restore()
    expect(session.hasSession).toBe(true)
    expect(session.restoreError).toBe('')
  })

  it.each(['logout', 'replace'])('does not revive an obsolete session after %s', async (action) => {
    localStorage.setItem(key, 'old-token')
    let resolve!: (value: typeof user) => void
    vi.mocked(getCurrentUser).mockReturnValue(new Promise((done) => { resolve = done }))
    const session = useSessionStore()
    const restoration = session.restore()
    session.clear()
    if (action === 'replace') session.start({ ...response, token: 'new-token', username: 'new-reader' }, false)
    resolve(user)
    await restoration
    expect(session.user?.username ?? null).toBe(action === 'replace' ? 'new-reader' : null)
  })

  it('keeps a usable in-memory session when persistence is blocked', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked') })
    const session = useSessionStore()
    session.start(response, true)
    expect(session.token).toBe('jwt-token')
    expect(session.hasSession).toBe(true)
    session.clear()
    expect(session.hasSession).toBe(false)
  })
})
