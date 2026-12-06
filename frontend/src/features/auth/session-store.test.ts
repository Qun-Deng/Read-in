import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

import { useSessionStore } from './session-store'

describe('session store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('persists and clears the future auth token', () => {
    const session = useSessionStore()

    session.setToken('jwt-token')
    expect(session.hasSession).toBe(true)
    expect(localStorage.getItem('readin.auth.token')).toBe('jwt-token')

    session.clear()
    expect(session.hasSession).toBe(false)
    expect(localStorage.getItem('readin.auth.token')).toBeNull()
  })
})
