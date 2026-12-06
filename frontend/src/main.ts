import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'

import App from './App.vue'
import { router } from './app/router'
import { setUnauthorizedHandler } from './shared/api/http'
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
app.use(router)
app.use(VueQueryPlugin, { queryClient })

setUnauthorizedHandler(() => {
  useSessionStore(pinia).clear()
  if (router.currentRoute.value.name !== 'login') {
    void router.replace('/login')
  }
})

app.mount('#app')
