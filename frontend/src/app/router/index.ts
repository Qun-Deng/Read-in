import { createRouter, createWebHistory } from 'vue-router'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/',
      name: 'home',
      component: () => import('@/features/book/BookshelfPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/login',
      name: 'login',
      component: () => import('@/features/auth/LoginPage.vue'),
    },
    {
      path: '/session-recovery',
      name: 'session-recovery',
      component: () => import('@/features/auth/SessionRecoveryPage.vue'),
    },
    {
      path: '/notes',
      name: 'notes',
      component: () => import('@/features/note/NotesPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/echoes',
      name: 'echoes',
      component: () => import('@/features/echo/EchoPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/stats',
      name: 'stats',
      component: () => import('@/features/stats/StatsPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/profile',
      name: 'profile',
      component: () => import('@/features/profile/AgentProfilePage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/read/:bookId',
      name: 'reader',
      component: () => import('@/features/reader/ReaderPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: '/',
    },
  ],
  scrollBehavior: () => ({ top: 0 }),
})
