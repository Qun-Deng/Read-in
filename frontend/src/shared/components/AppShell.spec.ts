import { mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { describe, expect, it, vi } from 'vitest'

import AppShell from './AppShell.vue'
import { NAV_ITEMS } from '@/shared/navigation'

vi.mock('@/features/auth/useAuthSession', () => ({
  useAuthSession: () => ({ session: { user: { username: 'reader', nickname: 'Reader' } }, logout: vi.fn() }),
}))

async function mountShell(active: (typeof NAV_ITEMS)[number]['key']) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: NAV_ITEMS.map((item) => ({ path: item.to, component: { template: '<div />' } })),
  })
  await router.push(NAV_ITEMS.find((item) => item.key === active)!.to)
  return mount(AppShell, {
    props: { active },
    slots: { default: '<p data-test="content">content</p>' },
    global: { plugins: [router] },
  })
}

describe('AppShell', () => {
  it('renders every nav item once in the sidebar', async () => {
    const wrapper = await mountShell('progress')
    expect(wrapper.findAll('nav')).toHaveLength(1)
    expect(wrapper.findAll('nav a').map(a => a.text())).toEqual(NAV_ITEMS.map(item => item.label))
    expect(wrapper.find('[data-test="content"]').exists()).toBe(true)
  })

  it('marks only the active item as the current page', async () => {
    const wrapper = await mountShell('progress')
    const current = wrapper.findAll('[aria-current="page"]')
    expect(current).toHaveLength(1)
    expect(current[0].text()).toBe('阅读进程')
  })
})
