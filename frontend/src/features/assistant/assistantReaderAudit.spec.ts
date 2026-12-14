import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import AssistantPage from './AssistantPage.vue'
import * as assistantApi from './assistantApi'
import * as agentApi from '@/features/agent/agentApi'

vi.mock('./assistantApi', async () => {
  const actual = await vi.importActual<typeof import('./assistantApi')>('./assistantApi')
  return {
    ...actual,
    listAssistantSessions: vi.fn(),
    getAssistantConversation: vi.fn(),
    renameAssistantSession: vi.fn(),
    deleteAssistantSession: vi.fn(),
  }
})

vi.mock('@/features/agent/agentApi', async () => {
  const actual = await vi.importActual<typeof import('@/features/agent/agentApi')>('@/features/agent/agentApi')
  return {
    ...actual,
    streamReadingAgent: vi.fn(),
    getMcpStatus: vi.fn(),
    confirmAgentProposal: vi.fn(),
  }
})

vi.mock('@/features/book/book-api', () => ({
  listBooks: vi.fn().mockResolvedValue({ records: [], total: 0, page: 1, size: 100 }),
}))

const mockedList = vi.mocked(assistantApi.listAssistantSessions)
const mockedMcpStatus = vi.mocked(agentApi.getMcpStatus)
const mockedStreamAgent = vi.mocked(agentApi.streamReadingAgent)

/**
 * Reader-experience audit for the library-wide assistant page.
 * `it.fails(...)` marks contracts the current page does not meet yet.
 */

async function mountPage(session?: number) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'root', component: { template: '<div />' } },
      { path: '/assistant', name: 'assistant', component: AssistantPage },
      { path: '/books', name: 'books', component: { template: '<div />' } },
      { path: '/books/:bookId', name: 'book', component: { template: '<div />' } },
      { path: '/progress', name: 'progress', component: { template: '<div />' } },
      { path: '/read/:bookId', name: 'reader', component: { template: '<div />' } },
      { path: '/settings', name: 'settings', component: { template: '<div />' } },
    ],
  })
  await router.push(session ? '/assistant?session=' + session : '/assistant')
  await router.isReady()

  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  const wrapper = mount(AssistantPage, {
    attachTo: document.body,
    global: {
      plugins: [createPinia(), router, [VueQueryPlugin, { queryClient }]],
    },
  })
  await flushPromises()
  return wrapper
}

async function ask(wrapper: Awaited<ReturnType<typeof mountPage>>, question: string): Promise<void> {
  const textarea = wrapper.get('textarea[aria-label="向伴读助手提问"]')
  await textarea.setValue(question)
  textarea.element.closest('form')!.dispatchEvent(new Event('submit', { cancelable: true }))
  await flushPromises()
}

function mockEmptySessions(): void {
  mockedList.mockResolvedValue([])
  mockedMcpStatus.mockResolvedValue([])
}

describe('AssistantPage reader audit', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    window.localStorage.clear()
    document.body.innerHTML = ''
    mockEmptySessions()
  })

  it('restores turn usage and binds a version button to the latest question after reopening', async () => {
    const time = new Date().toISOString()
    const message = {
      role: 'ASSISTANT' as const, status: 'COMPLETED' as const, createdAt: time, actions: [], citations: [],
    }
    vi.mocked(assistantApi.getAssistantConversation).mockResolvedValueOnce({
      id: 99, title: '比较', createdAt: time, updatedAt: time,
      messages: [
        { ...message, id: 1, requestId: 'stats', content: '阅读 20 分钟', usage: {
          model: 'direct-stats', totalTokens: 0, promptTokens: 0, completionTokens: 0, durationMs: 7,
        } },
        { ...message, id: 2, requestId: 'compare', content: '请选择版本', choices: ['1. 甲版', '2. 乙版'] },
      ],
    })
    mockedStreamAgent.mockResolvedValueOnce({
      sessionId: 99, requestId: 'reply', scopeLevel: 'LIBRARY', spoilerGuard: false,
      content: '比较结果', actions: [], citations: [],
    })
    const wrapper = await mountPage(99)
    expect(wrapper.get('[data-testid="turn-usage-meta"]').text()).toContain('直答 · 0 tok · 7ms')
    const button = wrapper.findAll('button').find(item => item.text() === '2. 乙版')!
    await button.trigger('click')
    await flushPromises()
    expect(mockedStreamAgent.mock.calls[0]?.[0]).toMatchObject({
      sessionId: 99, question: '第2个版本', replyTo: 'compare',
    })
    expect(button.attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })

  it('answers library questions with LIBRARY scope and no spoiler guard', async () => {
    mockedStreamAgent.mockResolvedValue({
      sessionId: 99,
      requestId: 'req',
      scopeLevel: 'LIBRARY',
      spoilerGuard: false,
      content: '这是跨书回答。',
      citations: [],
      actions: [],
    })

    const wrapper = await mountPage()
    await ask(wrapper, '我最近读的书里有哪些反复出现的主题？')

    expect(mockedStreamAgent).toHaveBeenCalledWith(
      expect.objectContaining({
        question: '我最近读的书里有哪些反复出现的主题？',
        scope: expect.objectContaining({ level: 'LIBRARY', spoilerGuard: false }),
      }),
      expect.anything(),
      expect.anything(),
    )
    wrapper.unmount()
  })

  it(
    'lets the reader narrow the library assistant to one book or a reading boundary',
    async () => {
      const wrapper = await mountPage()
      expect(wrapper.find('[data-testid="assistant-scope-switcher"]').exists()).toBe(true)
      wrapper.unmount()
    },
  )

  it(
    'keeps an expandable trace of what the agent did after answering',
    async () => {
      mockedStreamAgent.mockImplementation((request, _signal, handlers) => {
        handlers.onMeta?.({ sessionId: 99, requestId: request.requestId, scopeLevel: 'LIBRARY', spoilerGuard: false })
        handlers.onStep?.({
          node: 'tool_round',
          label: '检索与工具协同',
          summary: '第 1 轮调用：search_passages（累计证据 2 条）',
          durationMs: 12,
        })
        handlers.onText('跨书回答。')
        return Promise.resolve({
          sessionId: 99,
          requestId: request.requestId,
          scopeLevel: 'LIBRARY',
          spoilerGuard: false,
          content: '跨书回答。',
          citations: [],
          actions: [],
        })
      })

      const wrapper = await mountPage()
      await ask(wrapper, '这些书在呼应什么？')

      const steps = wrapper.get('[data-testid="assistant-steps"]')
      const toggle = steps.get('[data-testid="agent-trace-toggle"]')
      expect(toggle.attributes('aria-expanded')).toBe('false')
      await toggle.trigger('click')
      const timeline = wrapper.get('[data-testid="agent-trace-timeline"]')
      expect(timeline.text()).toContain('第 1 轮')
      expect(timeline.text()).toContain('检索原文')
      wrapper.unmount()
    },
  )

  it(
    'keeps library answers distinct from a guarded single-book recap',
    async () => {
      mockedStreamAgent.mockResolvedValue({
        sessionId: 99,
        requestId: 'req',
        scopeLevel: 'LIBRARY',
        spoilerGuard: false,
        content: '跨书回答。',
        citations: [],
        actions: [],
      })

      const wrapper = await mountPage()
      await ask(wrapper, '《局外人》最后发生了什么？')
      expect(mockedStreamAgent.mock.calls.at(-1)?.[0].scope).toEqual({ level: 'LIBRARY', spoilerGuard: false })
      expect(wrapper.text()).toContain('全库')
      expect(wrapper.text()).toContain('跨书回答。')
      wrapper.unmount()
    },
  )
})
