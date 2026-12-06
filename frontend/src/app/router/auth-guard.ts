import type { Pinia } from 'pinia'
import type { Router } from 'vue-router'

import { useSessionStore } from '@/features/auth/session-store'

export function installAuthGuard(router: Router, pinia: Pinia): void {
  router.beforeEach(async (to) => {
    const session = useSessionStore(pinia)
    if (to.name === 'session-recovery') {
      if (!session.token) return { name: 'login' }
      if (session.hasSession) return { name: 'home' }
      return true
    }

    try {
      await session.restore()
    } catch {
      return { name: 'session-recovery' }
    }

    if (to.meta.requiresAuth && !session.hasSession) return { name: 'login' }
    if (to.name === 'login' && session.hasSession) return { name: 'home' }
    return true
  })
}
