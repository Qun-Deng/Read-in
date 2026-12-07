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
      path: '/plan',
      name: 'plan',
      component: () => import('@/features/plan/PlanPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/settings',
      name: 'settings',
      component: () => import('@/features/settings/SettingsPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      // Legacy "画像与计划" page: the profile moved to settings, the plan to its own page.
      path: '/profile',
      redirect: (to) => (to.query.tab === 'plan'
        ? { path: '/plan', query: {} }
        : { path: '/settings', query: {}, hash: '#preferences' }),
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
