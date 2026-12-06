import { useRouter } from 'vue-router'

import { useSessionStore } from './session-store'

export function useAuthSession() {
  const session = useSessionStore()
  const router = useRouter()

  async function logout(): Promise<void> {
    session.clear()
    await router.replace('/login')
  }

  return { session, logout }
}
