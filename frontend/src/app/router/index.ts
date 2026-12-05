import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'

import { useAuthStore } from '@/features/auth/auth-store'

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    component: () => import('@/app/layouts/AuthLayout.vue'),
    children: [
      {
        path: '',
        name: 'login',
        component: () => import('@/features/auth/LoginPage.vue'),
      },
    ],
  },
  {
    path: '/',
    component: () => import('@/app/layouts/AppLayout.vue'),
    meta: { requiresAuth: true },
    children: [
      {
        path: '',
        name: 'library',
        component: () => import('@/features/library/LibraryPage.vue'),
      },
      {
        path: 'notes',
        name: 'notes',
        component: () => import('@/features/notes/NotesPage.vue'),
      },
      {
        path: 'stats',
        name: 'stats',
        component: () => import('@/features/stats/StatsPage.vue'),
      },
    ],
  },
  {
    path: '/read/:bookId',
    name: 'reader',
    component: () => import('@/features/reader/ReaderPage.vue'),
    meta: { requiresAuth: true },
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/shared/components/NotFoundPage.vue'),
  },
]

export const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior: () => ({ top: 0 }),
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (!auth.initialized) {
    await auth.hydrate()
  }
  if (to.meta.requiresAuth && !auth.isAuthenticated) {
    return {
      name: 'login',
      query: to.fullPath === '/' ? undefined : { redirect: to.fullPath },
    }
  }
  if (to.name === 'login' && auth.isAuthenticated) {
    return { name: 'library' }
  }
  return true
})
