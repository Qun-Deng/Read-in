import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'

import AssistantPage from './AssistantPage.vue'
import * as assistantApi from './assistantApi'
import * as agentApi from '@/features/agent/agentApi'
import { listBooks } from '@/features/book/book-api'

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
const mockedConversation = vi.mocked(assistantApi.getAssistantConversation)
const mockedRename = vi.mocked(assistantApi.renameAssistantSession)
const mockedDelete = vi.mocked(assistantApi.deleteAssistantSession)
const mockedStreamAgent = vi.mocked(agentApi.streamReadingAgent)
const mockedMcpStatus = vi.mocked(agentApi.getMcpStatus)

async function mountPage(initialPath = '/assistant') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', name: 'root', component: { template: '<div />' } },
      { path: '/assistant', name: 'assistant', component: AssistantPage },
      { path: '/home', name: 'home', component: { template: '<div />' } },
      { path: '/books', name: 'books', component: { template: '<div />' } },
      { path: '/books/:bookId', name: 'book', component: { template: '<div />' } },
      { path: '/progress', name: 'progress', component: { template: '<div />' } },
      { path: '/read/:bookId', name: 'reader', component: { template: '<div />' } },
      { path: '/settings', name: 'settings', component: { template: '<div />' } },
    ],
  })
  await router.push(initialPath)
  await router.isReady()

  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })

  const wrapper = mount(AssistantPage, {
    attachTo: document.body,
    global: {
      plugins: [createPinia(), router, [VueQueryPlugin, { queryClient }]],
    },
  })
  await flushPromises()
  return { wrapper, router }
}

describe('AssistantPage', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    window.localStorage.clear()
    document.body.innerHTML = ''
    mockedMcpStatus.mockResolvedValue([
      { key: 'webSearch', label: 'Open WebSearch 联网', toolName: 'search_web', enabled: true, connected: false, discoveredTools: 0 },
    ])
    mockedList.mockResolvedValue([
      {
        id: 11,
        title: '《西线无战事》主题梳理',
        preview: '我最近读的书里，有哪些反复出现的主题？',
        questionCount: 1,
        createdAt: new Date().toISOString(),
        updatedAt: new Date().toISOString(),
      },
      {
        id: 12,
        title: null,
        preview: '帮我回顾一下这周读了什么',
        questionCount: 1,
        createdAt: new Date().toISOString(),
        updatedAt: new Date().toISOString(),
      },
    ])
    mockedConversation.mockResolvedValue({
      id: 11,
      title: '《西线无战事》主题梳理',
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
      messages: [
        {
          id: 1,
          requestId: 'req-1',
          role: 'USER',
          content: '我最近读的书里，有哪些反复出现的主题？',
          status: 'COMPLETED',
          createdAt: new Date().toISOString(),
          citations: [],
          actions: [],
        },
        {
          id: 2,
          requestId: 'req-1',
          role: 'ASSISTANT',
          content: '### 主题群\n\n**一、战争作为日常**[N1]——「战争」与「战报」。',
          status: 'COMPLETED',
          createdAt: new Date().toISOString(),
          citations: [
            {
              label: 'N1',
              type: 'NOTE',
              refId: 5,
              bookId: 1,
              bookTitle: '西线无战事',
              chapterTitle: '第一章',
              excerpt: '战报变得冰冷而日常。',
              cfi: 'epubcfi(/6/4)',
              spineIndex: null,
            },
          ],
          actions: [],
        },
      ],
    })
  })

  it('toggles and persists collapsible sidebar state', async () => {
    const { wrapper } = await mountPage()

    expect(wrapper.find('[data-testid="assistant-sidebar"]').exists()).toBe(true)
    await wrapper.get('[data-testid="assistant-sidebar-collapse"]').trigger('click')
    expect(wrapper.find('[data-testid="assistant-sidebar"]').exists()).toBe(false)
    expect(window.localStorage.getItem('readin.assistant.sidebarCollapsed')).toBe('1')

    await wrapper.get('[data-testid="assistant-sidebar-expand"]').trigger('click')
    expect(wrapper.find('[data-testid="assistant-sidebar"]').exists()).toBe(true)
    expect(window.localStorage.getItem('readin.assistant.sidebarCollapsed')).toBe('0')
    wrapper.unmount()
  })

  it('renders Markdown answers with citation buttons and prefers session title over preview', async () => {
    const { wrapper } = await mountPage('/assistant?session=11')

    expect(wrapper.get('[data-testid="assistant-active-title"]').text()).toBe('《西线无战事》主题梳理')
    const answer = wrapper.get('[data-testid="assistant-answer-completed"]')
    expect(answer.find('h3').text()).toBe('主题群')
    expect(answer.find('strong').text()).toContain('一、战争作为日常')
    expect(answer.text()).not.toContain('**')
    expect(answer.find('button[aria-label="依据 N1：西线无战事"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('renames a session inline from the sidebar', async () => {
    mockedRename.mockResolvedValue({
      id: 12,
      title: '本周阅读复盘',
      preview: '帮我回顾一下这周读了什么',
      questionCount: 1,
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
    })

    const { wrapper } = await mountPage()
    await wrapper.get('button[aria-label="重命名对话：帮我回顾一下这周读了什么"]').trigger('click')
    const input = wrapper.get('input[aria-label="对话标题"]')
    await input.setValue('本周阅读复盘')
    await input.trigger('submit')
    await flushPromises()

    expect(mockedRename).toHaveBeenCalledWith(12, '本周阅读复盘')
    expect(wrapper.text()).toContain('本周阅读复盘')
    wrapper.unmount()
  })

  it('deletes the active session after confirmation and resets to a new conversation', async () => {
    mockedDelete.mockResolvedValue(null)
    const { wrapper, router } = await mountPage('/assistant?session=11')

    await wrapper.get('button[aria-label="删除对话：《西线无战事》主题梳理"]').trigger('click')
    await flushPromises()

    const dialog = document.body.querySelector('[role="dialog"]')
    expect(dialog).toBeTruthy()
    const confirmBtn = Array.from(dialog!.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === '删除',
    )
    expect(confirmBtn).toBeTruthy()
    confirmBtn!.click()
    await flushPromises()

    expect(mockedDelete).toHaveBeenCalledWith(11)
    expect(router.currentRoute.value.query.session).toBeUndefined()
    expect(wrapper.find('[data-testid="assistant-welcome"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('searches the bookshelf by title for the single-book scope', async () => {
    const { wrapper } = await mountPage()
    await flushPromises()
    await wrapper.get('[aria-label="搜索书名"]').setValue('局外')
    await new Promise(resolve => setTimeout(resolve, 320))
    await flushPromises()

    expect(listBooks).toHaveBeenCalledWith({ page: 1, size: 100, keyword: '局外' })
    wrapper.unmount()
  })

  it('narrows to a single book read-so-far scope', async () => {
    vi.mocked(listBooks).mockResolvedValue({
      records: [{
        id: 7,
        title: '局外人',
        author: '阿尔贝·加缪',
        fileName: 'alibi.epub',
        fileSize: 1024,
        status: 'READING',
        createdAt: '2026-12-12T08:00:00Z',
      }],
      total: 1,
      page: 1,
      size: 100,
      pages: 1,
    })
    mockedStreamAgent.mockResolvedValue({
      sessionId: 99,
      requestId: 'req-book',
      scopeLevel: 'READ_SO_FAR',
      spoilerGuard: true,
      content: '回答。',
      citations: [],
      actions: [],
    })

    const { wrapper } = await mountPage()
    await flushPromises()
    await vi.waitFor(() => {
      expect(wrapper.get('[aria-label="收窄到单本书"]').findAll('option').length).toBe(2)
    })
    const bookSelect = wrapper.get('[aria-label="收窄到单本书"]')
    ;(bookSelect.element as HTMLSelectElement).value = '7'
    await bookSelect.trigger('change')
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '已读防剧透')!.trigger('click')
    const textarea = wrapper.get('textarea[aria-label="向伴读助手提问"]')
    await textarea.setValue('这人是谁？')
    await textarea.element.closest('form')!.dispatchEvent(new Event('submit', { cancelable: true }))
    await flushPromises()

    expect(mockedStreamAgent).toHaveBeenCalledWith(
      expect.objectContaining({
        scope: expect.objectContaining({
          level: 'READ_SO_FAR',
          bookId: 7,
          spoilerGuard: true,
        }),
      }),
      expect.anything(),
      expect.anything(),
    )
    wrapper.unmount()
  })

  it('adds a newly started conversation to the sidebar immediately on meta and sends LIBRARY scope with graphAnchor and MCP toggle', async () => {
    let resolveAnswer!: (value: agentApi.ReadingAgentDone) => void
    mockedStreamAgent.mockImplementation((request, _signal, handlers) => {
      handlers.onMeta?.({ sessionId: 99, requestId: request.requestId, scopeLevel: 'LIBRARY', spoilerGuard: false })
      return new Promise((resolve) => {
        resolveAnswer = resolve
      })
    })

    const { wrapper } = await mountPage('/assistant?mode=IDEA_SYNTHESIS&concept=%E8%8D%92%E8%AF%9E')
    const mcpToggle = wrapper.get('[data-testid="assistant-external-knowledge-toggle"]')
    expect(mcpToggle.attributes('aria-checked')).toBe('false')
    await mcpToggle.trigger('click')
    expect(mcpToggle.attributes('aria-checked')).toBe('true')
    const textarea = wrapper.get('textarea[aria-label="向伴读助手提问"]')
    await textarea.setValue('局外人里的荒诞感是什么？')
    await textarea.element.closest('form')!.dispatchEvent(new Event('submit', { cancelable: true }))
    await flushPromises()

    expect(mockedStreamAgent).toHaveBeenCalledWith(
      expect.objectContaining({
        question: '局外人里的荒诞感是什么？',
        intentHint: 'IDEA_SYNTHESIS',
        scope: expect.objectContaining({
          level: 'LIBRARY',
          spoilerGuard: false,
          allowExternalKnowledge: true,
          graphAnchor: expect.objectContaining({ concept: '荒诞' }),
        }),
      }),
      expect.anything(),
      expect.anything(),
    )

    // Session appears in the sidebar immediately while the response is still streaming.
    const sidebar = wrapper.get('[data-testid="assistant-sidebar"]')
    expect(sidebar.text()).toContain('局外人里的荒诞感是什么？')
    expect(wrapper.get('[data-testid="assistant-active-title"]').text()).toBe('局外人里的荒诞感是什么？')

    const answer: agentApi.ReadingAgentDone = {
      sessionId: 99,
      requestId: 'req',
      scopeLevel: 'LIBRARY',
      spoilerGuard: false,
      content: '荒诞感来自追问与沉默之间的张力。',
      citations: [],
      actions: [],
    }
    resolveAnswer(answer)
    await flushPromises()

    mockedStreamAgent.mockResolvedValueOnce(answer)
    await textarea.setValue('帮我回顾一下这周读了什么')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    const followUp = mockedStreamAgent.mock.calls[1]![0]
    expect(followUp.sessionId).toBe(99)
    expect(followUp).not.toHaveProperty('intentHint')
    expect(followUp.scope).not.toHaveProperty('graphAnchor')
    wrapper.unmount()
  })
})
