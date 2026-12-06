const TOKEN_KEY = 'readin.auth.token'

function read(storage: 'localStorage' | 'sessionStorage'): string | null {
  try {
    return window[storage].getItem(TOKEN_KEY)
  } catch {
    return null
  }
}

export function getStoredToken(): string | null {
  return read('sessionStorage') || read('localStorage')
}

export function setStoredToken(token: string, remember = false): void {
  clearStoredToken()
  try {
    window[remember ? 'localStorage' : 'sessionStorage'].setItem(TOKEN_KEY, token)
  } catch {
    // Authentication still works in memory when browser storage is unavailable.
  }
}

export function clearStoredToken(): void {
  for (const storage of ['localStorage', 'sessionStorage'] as const) {
    try {
      window[storage].removeItem(TOKEN_KEY)
    } catch {
      // Attempt both stores even when one is unavailable.
    }
  }
}
