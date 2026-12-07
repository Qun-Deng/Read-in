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
  it('renders every nav item in both the sidebar and the mobile nav', async () => {
    const wrapper = await mountShell('progress')
    for (const nav of wrapper.findAll('nav')) {
      expect(nav.findAll('a').map((a) => a.text())).toEqual(NAV_ITEMS.map((item) => item.label))
    }
    expect(wrapper.findAll('nav')).toHaveLength(2)
    expect(wrapper.find('[data-test="content"]').exists()).toBe(true)
  })

  it('marks only the active item as the current page', async () => {
    const wrapper = await mountShell('progress')
    const current = wrapper.findAll('[aria-current="page"]')
    expect(current).toHaveLength(2)
    for (const link of current) expect(link.text()).toBe('阅读进程')
  })
})
