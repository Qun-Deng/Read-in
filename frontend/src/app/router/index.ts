import { createRouter, createWebHistory } from 'vue-router'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/',
      name: 'home',
      component: () => import('@/features/home/HomePage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/assistant',
      name: 'assistant',
      component: () => import('@/features/assistant/AssistantPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      path: '/books',
      name: 'bookshelf',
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
      path: '/reflections',
      redirect: ({ query }) => typeof query.bookId === 'string' && /^[1-9]\d*$/.test(query.bookId)
        ? { name: 'book', params: { bookId: query.bookId }, query: { tab: 'reflections' } }
        : { name: 'bookshelf', query: {} },
    },
    // 全部笔记 was folded into each book's detail page.
    { path: '/notes', redirect: '/books' },
    {
      path: '/graph',
      alias: '/echoes',
      redirect: { name: 'progress', query: { tab: 'graph' } },
    },
    {
      path: '/progress',
      name: 'progress',
      component: () => import('@/features/progress/ProgressPage.vue'),
      meta: { requiresAuth: true },
    },
    { path: '/stats', redirect: { path: '/progress', query: { tab: 'stats' } } },
    { path: '/plan', redirect: { path: '/progress', query: {} } },
    {
      path: '/settings',
      name: 'settings',
      component: () => import('@/features/settings/SettingsPage.vue'),
      meta: { requiresAuth: true },
    },
    {
      // Legacy "画像与计划" page: the profile moved to settings, the plan to 阅读进程.
      path: '/profile',
      redirect: (to) => (to.query.tab === 'plan'
        ? { path: '/progress', query: {} }
        : { path: '/settings', query: {}, hash: '#preferences' }),
    },
    {
      path: '/books/:bookId(\\d+)',
      name: 'book',
      component: () => import('@/features/book/BookDetailPage.vue'),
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
      name: 'not-found',
      component: () => import('@/shared/components/NotFoundPage.vue'),
    },
  ],
  scrollBehavior: () => ({ top: 0 }),
})
