import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import {
  forgetMemory,
  getMemoryBrief,
  listMemories,
  setMemoryEnabled,
  refreshMemoryBrief,
  updateMemoryBrief,
} from './memoryApi'
import MemoryPanel from './MemoryPanel.vue'

vi.mock('./memoryApi', async (importOriginal) => ({
  ...(await importOriginal<typeof import('./memoryApi')>()),
  listMemories: vi.fn(),
  setMemoryEnabled: vi.fn(),
  forgetMemory: vi.fn(),
  getMemoryBrief: vi.fn(),
  updateMemoryBrief: vi.fn(),
  refreshMemoryBrief: vi.fn(),
}))

function mountPanel() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(MemoryPanel, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
      stubs: { Teleport: true },
    },
  })
}

const sampleBrief = {
  version: 2,
  contentMd: '## 显式偏好（最高优先级）\n- 严禁剧透\n\n## 长期阅读洞察\n- 关注存在主义',
  tokenCount: 68,
  userEditedAt: null,
  updatedAt: '2026-12-11T08:00:00Z',
}

describe('MemoryPanel', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(getMemoryBrief).mockResolvedValue(sampleBrief)
  })

  it('renders editable MEMORY.md brief and saves manual edits and refreshes', async () => {
    vi.mocked(listMemories).mockResolvedValue([])
    vi.mocked(updateMemoryBrief).mockResolvedValue({
      ...sampleBrief,
      version: 3,
      contentMd: '## 显式偏好（最高优先级）\n- 回答尽量简洁，严禁剧透',
      tokenCount: 42,
      userEditedAt: '2026-12-11T09:00:00Z',
    })
    vi.mocked(refreshMemoryBrief).mockResolvedValue({
      ...sampleBrief,
      version: 4,
      contentMd: '## 显式偏好（最高优先级）\n- 回答尽量简洁，严禁剧透\n\n## 长期阅读洞察\n- 更新洞察',
      tokenCount: 75,
      userEditedAt: '2026-12-11T09:00:00Z',
    })

    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.get('[data-testid="memory-brief-version"]').text()).toBe('v2')
    expect(wrapper.get('[data-testid="memory-brief-tokens"]').text()).toContain('68')
    expect(wrapper.get('[data-testid="memory-brief-content"]').text()).toContain('严禁剧透')

    await wrapper.get('[data-testid="memory-brief-edit"]').trigger('click')
    await wrapper.get('[data-testid="memory-brief-editor"]').setValue('## 显式偏好（最高优先级）\n- 回答尽量简洁，严禁剧透')
    await wrapper.get('[data-testid="memory-brief-save"]').trigger('click')
    await flushPromises()

    expect(updateMemoryBrief).toHaveBeenCalledWith('## 显式偏好（最高优先级）\n- 回答尽量简洁，严禁剧透')
    expect(wrapper.get('[data-testid="memory-brief-version"]').text()).toBe('v3')

    await wrapper.get('[data-testid="memory-brief-refresh"]').trigger('click')
    expect(refreshMemoryBrief).not.toHaveBeenCalled()
    await wrapper.findAll('button').find(b => b.text() === '确认整理')!.trigger('click')
    await flushPromises()
    expect(refreshMemoryBrief).toHaveBeenCalledTimes(1)
    expect(wrapper.get('[data-testid="memory-brief-version"]').text()).toBe('v4')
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

    await wrapper.findAll('button').find(b => b.text() === '停用')!.trigger('click')
    await flushPromises()
    expect(setMemoryEnabled).toHaveBeenCalledWith(15, false)
    await wrapper.get('[data-testid="memory-forget-button"]').trigger('click')
    expect(forgetMemory).not.toHaveBeenCalled()
    await wrapper.findAll('button').find(b => b.text() === '确认遗忘')!.trigger('click')
    await flushPromises()
    expect(forgetMemory).toHaveBeenCalledWith(15)
    expect(listMemories).toHaveBeenCalledTimes(3)
  })

  it('renders a clear empty state when no memories exist yet', async () => {
    vi.mocked(listMemories).mockResolvedValue([])

    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.get('[data-testid="memory-empty"]').text()).toContain('还没有沉淀下长期记忆')
  })
})
