import { createApp, watch } from 'vue'
import { createPinia } from 'pinia'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'

import App from './App.vue'
import { router } from './app/router'
import { setAuthTokenProvider, setUnauthorizedHandler } from './shared/api/http'
import { installAuthGuard } from './app/router/auth-guard'
import { useSessionStore } from './features/auth/session-store'
import './styles/main.css'

const app = createApp(App)
const pinia = createPinia()
const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 15_000,
      retry: 1,
      refetchOnWindowFocus: false,
    },
  },
})

app.use(pinia)
const session = useSessionStore(pinia)
setAuthTokenProvider(() => session.token)
watch(() => session.token, () => queryClient.clear(), { flush: 'sync' })

setUnauthorizedHandler(() => {
  session.clear()
  if (router.currentRoute.value.name !== 'login') {
    void router.replace('/login')
  }
})

installAuthGuard(router, pinia)
app.use(router)
app.use(VueQueryPlugin, { queryClient })

app.mount('#app')
