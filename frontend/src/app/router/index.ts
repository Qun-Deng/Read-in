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
      path: '/read/:bookId',
      name: 'reader',
      component: () => import('@/features/reader/ReaderPlaceholderPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: '/',
    },
  ],
  scrollBehavior: () => ({ top: 0 }),
})
