import { describe, expect, it, vi } from 'vitest'

import { clearStoredToken, getStoredToken, setStoredToken } from './token'

describe('token storage', () => {
  it('prefers the tab session and removes old credentials when switching persistence', () => {
    localStorage.setItem('readin.auth.token', 'persistent')
    sessionStorage.setItem('readin.auth.token', 'tab')
    expect(getStoredToken()).toBe('tab')
    setStoredToken('next', true)
    expect(getStoredToken()).toBe('next')
    expect(sessionStorage.length).toBe(0)
    setStoredToken('temporary')
    expect(getStoredToken()).toBe('temporary')
    expect(localStorage.length).toBe(0)
    clearStoredToken()
    expect(getStoredToken()).toBeNull()
  })

  it('tolerates storage security errors', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('blocked') })
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked') })
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => { throw new Error('blocked') })
    expect(getStoredToken()).toBeNull()
    expect(() => setStoredToken('token')).not.toThrow()
    expect(() => clearStoredToken()).not.toThrow()
  })
})
