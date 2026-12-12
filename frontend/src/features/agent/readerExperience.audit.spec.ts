import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest, http } from '@/shared/api/http'
import type { SelectionAskRequest } from '@/features/reader/components/HighlightPopover.vue'
import BookChatPanel from '@/features/chat/BookChatPanel.vue'

vi.mock('@/shared/api/http', () => ({
  apiRequest: vi.fn(),
  http: { post: vi.fn() },
}))

/**
 * Reader-experience audit for the book-mode companion.
 *
 * Every `it.fails(...)` below is an expected-to-fail contract that encodes how a reader
 * expects the panel to behave. A green run means the defect still exists; when one of
 * these starts passing, the behaviour changed and the test should be promoted to `it`.
 */

function frame(event: string, data: unknown): string {
  return `event:${event}\ndata:${JSON.stringify(data)}\n\n`
}

function closedStream(body: string): ReadableStream<Uint8Array> {
  const bytes = new TextEncoder().encode(body)
  return new ReadableStream({
    start(controller) {
      controller.enqueue(bytes)
      controller.close()
    },
  })
}

interface ControlledStream {
  stream: ReadableStream<Uint8Array>
  push: (body: string) => void
  close: () => void
}

function controlledStream(): ControlledStream {
  let controller: ReadableStreamDefaultController<Uint8Array> | null = null
  const stream = new ReadableStream<Uint8Array>({
    start(ctrl) {
      controller = ctrl
    },
  })
  return {
    stream,
    push: (body: string) => controller?.enqueue(new TextEncoder().encode(body)),
    close: () => controller?.close(),
  }
}

const selectionAsk: SelectionAskRequest = {
  selection: {
    cfiRange: 'epubcfi(/6/22!/4/2:0,/6/22!/4/2:3)',
    quoteText: '默尔索',
    chapterTitle: '五',
    beforeContext: '今天，妈妈死了。',
    afterContext: '也许是在昨天，我搞不清。',
    x: 100,
    y: 100,
    width: 40,
    height: 20,
  },
  question: '「默尔索」是谁（或指什么）？请仅依据我已读到的前文回答，不要剧透后续情节。',
  intentHint: 'WHO_IS_THIS',
  autoSend: true,
}

function mountPanel(
  parseStatus: 'READY' | 'INDEXING' = 'READY',
  extraProps: { spineIndex?: number; selectionAsk?: SelectionAskRequest | null } = {},
) {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(BookChatPanel, {
    props: { bookId: 7, parseStatus, spineIndex: 11, ...extraProps },
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
    },
  })
}

function mockSessionList(): void {
  vi.mocked(apiRequest).mockImplementation(async (config) => {
    if (config.url === '/books/7/chat/sessions') return []
    if (config.url === '/agent/mcp/status') return []
    return []
  })
}

async function submit(wrapper: ReturnType<typeof mountPanel>, text: string): Promise<void> {
  await wrapper.get('textarea').setValue(text)
  await wrapper.get('form').trigger('submit')
  await flushPromises()
}

function lastAgentRequest(): Record<string, any> {
  const calls = vi.mocked(http.post).mock.calls.filter(([url]) => url === '/agent/stream')
  expect(calls.length).toBeGreaterThan(0)
  return calls[calls.length - 1]![1] as Record<string, any>
}

describe('BookChatPanel reader audit', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    window.sessionStorage.clear()
    mockSessionList()
  })

  it('defaults to the spoiler-safe READ_SO_FAR scope', async () => {
    vi.mocked(http.post).mockResolvedValue({
      data: closedStream(frame('done', {
        sessionId: 11,
        requestId: 'r-default',
        scopeLevel: 'READ_SO_FAR',
        spoilerGuard: true,
        content: '默认已读范围。',
        citations: [],
        actions: [],
      })),
    })

    const wrapper = mountPanel()
    await flushPromises()
    expect(wrapper.find('[data-testid="spoiler-guard-badge"]').exists()).toBe(true)

    await submit(wrapper, '这本书讲了什么？')

    const request = lastAgentRequest()
    expect(request.scope).toMatchObject({ level: 'READ_SO_FAR', spoilerGuard: true })
  })

  it('auto-sends a selection ask as SELECTION scope', async () => {
    vi.mocked(http.post).mockResolvedValue({
      data: closedStream(frame('done', {
        sessionId: 12,
        requestId: 'r-selection',
        scopeLevel: 'SELECTION',
        spoilerGuard: true,
        content: '按选中片段回答。',
        citations: [],
        actions: [],
      })),
    })

    mountPanel('READY', { selectionAsk })
    await flushPromises()
    await flushPromises()

    const request = lastAgentRequest()
    expect(request.scope).toMatchObject({
      level: 'SELECTION',
      spoilerGuard: true,
      selection: expect.objectContaining({ quote: '默尔索' }),
    })
  })

  it(
    'keeps the reader\u2019s 整本书 choice when the companion drawer is closed and reopened',
    async () => {
      const first = mountPanel()
      await flushPromises()
      const wholeBook = first.get('[data-testid="book-scope-switcher"]')
        .findAll('button')
        .find(button => button.text() === '整本书')!
      await wholeBook.trigger('click')
      expect(first.find('[data-testid="spoiler-guard-badge"]').exists()).toBe(false)
      first.unmount()

      // The reader closes the drawer to keep reading, then opens it again.
      const reopened = mountPanel()
      await flushPromises()
      expect(reopened.find('[data-testid="spoiler-guard-badge"]').exists()).toBe(false)
    },
  )

  it(
    'lets the reader change scope while an answer is streaming instead of silently ignoring it',
    async () => {
      vi.mocked(http.post).mockReturnValue(new Promise(() => {}) as never)

      const wrapper = mountPanel()
      await flushPromises()
      await submit(wrapper, '先回答这个问题')

      const wholeBook = wrapper.get('[data-testid="book-scope-switcher"]')
        .findAll('button')
        .find(button => button.text() === '整本书')!
      expect(wholeBook.attributes('disabled')).toBeUndefined()
    },
  )

  it(
    'keeps a durable, reviewable trace after the answer finishes',
    async () => {
      const controlled = controlledStream()
      vi.mocked(http.post).mockResolvedValue({ data: controlled.stream })

      const wrapper = mountPanel()
      await flushPromises()
      await submit(wrapper, '帮我回顾读到这里的情节。')

      controlled.push(frame('step', {
        node: 'tool_round',
        label: '检索与工具协同',
        summary: '第 1 轮调用：search_passages（累计证据 2 条）',
        durationMs: 10,
      }))
      await flushPromises()
      controlled.push(frame('done', {
        sessionId: 14,
        requestId: 'r-trace',
        scopeLevel: 'READ_SO_FAR',
        spoilerGuard: true,
        content: '情节回顾。',
        citations: [],
        actions: [],
      }))
      controlled.close()
      await flushPromises()
      await flushPromises()

      const steps = wrapper.get('[data-testid="book-agent-steps"]')
      expect(steps.find('[data-testid="agent-trace-toggle"]').exists()).toBe(true)
      await steps.get('[data-testid="agent-trace-toggle"]').trigger('click')
      const timeline = wrapper.get('[data-testid="agent-trace-timeline"]')
      expect(timeline.text()).toContain('第 1 轮')
      expect(timeline.text()).toContain('检索原文')
    },
  )

  it(
    'distinguishes repeated retrieval rounds instead of rendering identical chips',
    async () => {
      const controlled = controlledStream()
      vi.mocked(http.post).mockResolvedValue({ data: controlled.stream })

      const wrapper = mountPanel()
      await flushPromises()
      await submit(wrapper, '默尔索是谁？')

      controlled.push(frame('step', {
        node: 'tool_round',
        label: '检索与工具协同',
        summary: '第 1 轮调用：search_passages（累计证据 2 条）',
        durationMs: 10,
      }))
      controlled.push(frame('step', {
        node: 'tool_round',
        label: '检索与工具协同',
        summary: '第 2 轮调用：explore_knowledge_graph（累计证据 3 条）',
        durationMs: 10,
      }))
      await flushPromises()

      const steps = wrapper.get('[data-testid="book-agent-status"]')
      await steps.get('[data-testid="agent-trace-toggle"]').trigger('click')
      const timeline = wrapper.get('[data-testid="agent-trace-timeline"]')
      expect(timeline.text()).toContain('第 1 轮')
      expect(timeline.text()).toContain('第 2 轮')
    },
  )

  it(
    'does not expose internal snake_case tool ids in the reader-facing status line',
    async () => {
      const controlled = controlledStream()
      vi.mocked(http.post).mockResolvedValue({ data: controlled.stream })

      const wrapper = mountPanel()
      await flushPromises()
      await submit(wrapper, '默尔索是谁？')

      controlled.push(frame('step', {
        node: 'tool_round',
        label: '检索与工具协同',
        summary: '第 2 轮调用：explore_knowledge_graph（累计证据 3 条）',
        durationMs: 10,
      }))
      await flushPromises()

      const status = wrapper.get('[data-testid="book-agent-status"]')
      expect(status.text()).not.toContain('explore_knowledge_graph')
    },
  )

  it(
    'reports the evidence that actually reached the model, not every registered hit',
    async () => {
      const controlled = controlledStream()
      vi.mocked(http.post).mockResolvedValue({ data: controlled.stream })

      const wrapper = mountPanel()
      await flushPromises()
      await submit(wrapper, '默尔索是谁？')

      controlled.push(frame('context', {
        scopeLevel: 'READ_SO_FAR',
        spoilerGuard: true,
        toolCalls: 6,
        decisionRounds: 3,
        evidence: 17,
        hydratedEvidence: 3,
        evidenceTokens: 154,
      }))
      await flushPromises()

      const status = wrapper.get('[data-testid="book-agent-status"]')
      expect(status.text()).toContain('3 条')
      expect(status.text()).not.toContain('17 条')
    },
  )

  it(
    'does not silently switch the visible 整本书 scope back to READ_SO_FAR when a quick prompt is tapped',
    async () => {
      vi.mocked(http.post).mockResolvedValue({
        data: closedStream(frame('done', {
          sessionId: 15,
          requestId: 'r-chip',
          scopeLevel: 'WHOLE_BOOK',
          spoilerGuard: false,
          content: '按整本书回答。',
          citations: [],
          actions: [],
        })),
      })

      const wrapper = mountPanel()
      await flushPromises()
      const wholeBook = wrapper.get('[data-testid="book-scope-switcher"]')
        .findAll('button')
        .find(button => button.text() === '整本书')!
      await wholeBook.trigger('click')

      const chip = wrapper.findAll('button').find(button => button.text() === '接上戏')!
      await chip.trigger('click')
      await flushPromises()

      const request = lastAgentRequest()
      expect(request.scope).toMatchObject({ level: 'WHOLE_BOOK', spoilerGuard: false })
    },
  )

  it(
    'offers a discoverable background-knowledge path even when no external MCP server is enabled',
    async () => {
      const wrapper = mountPanel()
      await flushPromises()

      const text = wrapper.text()
      expect(text).toContain('背景')
      expect(text).toContain('书籍资料')
    },
  )
})
