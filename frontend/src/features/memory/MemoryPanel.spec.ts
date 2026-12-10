import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { forgetMemory, listMemories } from './memoryApi'
import MemoryPanel from './MemoryPanel.vue'

vi.mock('./memoryApi', async (importOriginal) => ({
  ...(await importOriginal<typeof import('./memoryApi')>()),
  listMemories: vi.fn(),
  forgetMemory: vi.fn(),
}))

function mountPanel() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(MemoryPanel, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
    },
  })
}

describe('MemoryPanel', () => {
  beforeEach(() => {
    vi.resetAllMocks()
  })

  it('renders active episodic memories and forgets a memory on click', async () => {
    vi.mocked(listMemories).mockResolvedValue([
      {
        id: 15,
        type: 'INSIGHT',
        content: '读者在《局外人》与《西西弗神话》中反复追踪荒诞与清醒反抗。',
        sourceSessionId: 3,
        bookIds: [1, 2],
        salience: 0.9,
        lastAccessedAt: null,
        createdAt: '2026-12-10T08:00:00Z',
      },
    ])
    vi.mocked(forgetMemory).mockResolvedValue(undefined)

    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.findAll('[data-testid="memory-item"]')).toHaveLength(1)
    expect(wrapper.text()).toContain('阅读洞察')
    expect(wrapper.text()).toContain('重要度 90%')
    expect(wrapper.text()).toContain('荒诞与清醒反抗')

    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(forgetMemory).toHaveBeenCalledWith(15)
    expect(listMemories).toHaveBeenCalledTimes(2)
  })

  it('renders a clear empty state when no memories exist yet', async () => {
    vi.mocked(listMemories).mockResolvedValue([])

    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.get('[data-testid="memory-empty"]').text()).toContain('还没有沉淀下长期记忆')
  })
})
