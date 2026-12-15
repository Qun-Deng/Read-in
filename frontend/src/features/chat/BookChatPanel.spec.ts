import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest, http } from '@/shared/api/http'
import type { SelectionAskRequest } from '@/features/reader/components/HighlightPopover.vue'
import BookChatPanel from './BookChatPanel.vue'

vi.mock('@/shared/api/http', () => ({
  apiRequest: vi.fn(),
  http: { post: vi.fn() },
}))

function responseStream(body: string): ReadableStream<Uint8Array> {
  const bytes = new TextEncoder().encode(body)
  return new ReadableStream({
    start(controller) {
      controller.enqueue(bytes)
      controller.close()
    },
  })
}

function mountPanel(
  parseStatus: 'READY' | 'INDEXING' = 'READY',
  extraProps: {
    spineIndex?: number
    chapterFraction?: number
    pageAnchorExcerpt?: string
    selectionAsk?: SelectionAskRequest | null
  } = {},
) {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(BookChatPanel, {
    props: { bookId: 7, parseStatus, ...extraProps },
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
    },
  })
}

describe('BookChatPanel', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    window.sessionStorage.clear()
  })

  it('loads the latest conversation and renders verified citations', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.url === '/ai/usage/runs/54') {
        return { foregroundCalls: 2, backgroundCalls: 1, foregroundCostUsd: 0.002, backgroundCostUsd: null }
      }
      if (config.url === '/books/7/chat/sessions') {
        return [{
          id: 11,
          preview: '作者如何看待时间？',
          questionCount: 1,
          createdAt: '2026-12-07T08:00:00Z',
          updatedAt: '2026-12-07T08:01:00Z',
        }]
      }
      if (config.url === '/books/7/chat/sessions/11') {
        return {
          id: 11,
          bookId: 7,
          createdAt: '2026-12-07T08:00:00Z',
          updatedAt: '2026-12-07T08:01:00Z',
          messages: [{
            id: 1,
            requestId: 'request-1',
            role: 'USER',
            content: '作者如何看待时间？',
            status: 'COMPLETED',
            reviewSpineIndex: null,
            maxChunkIndex: null,
            createdAt: '2026-12-07T08:00:00Z',
            citations: [],
          }, {
            id: 2,
            requestId: 'request-1',
            role: 'ASSISTANT',
            content: '时间来自记忆。[C1]',
            usage: { runId: 54, model: 'reader', totalTokens: 400, durationMs: 100 },
            status: 'COMPLETED',
            reviewSpineIndex: null,
            maxChunkIndex: null,
            createdAt: '2026-12-07T08:01:00Z',
            citations: [{
              label: 'C1',
              chunkId: 3,
              chapterTitle: '第二章',
              spineIndex: 2,
              chunkIndex: 4,
              excerpt: '时间并不是刻度。',
            }, {
              label: 'C2', chunkId: 4, bookId: 8, chapterTitle: '另一章', spineIndex: 1, chunkIndex: 0, excerpt: '其他书的内容',
            }],
            steps: [{
              stepIndex: 1,
              nodeName: 'tool:search_web',
              summary: '联网搜索「时间是什么」',
              durationMs: 320,
            }],
          }],
        }
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await flushPromises()

    expect(wrapper.text()).toContain('作者如何看待时间？')
    expect(wrapper.text()).toContain('时间来自记忆。')
    expect(wrapper.get('[aria-label="查看依据 C1"]').text()).toBe('C1')
    expect(wrapper.text()).toContain('时间并不是刻度。')
    const usage = wrapper.get('[data-testid="turn-usage-meta"]')
    expect(usage.text()).toContain('reader · 400 tok')
    expect(apiRequest).not.toHaveBeenCalledWith(expect.objectContaining({ url: '/ai/usage/runs/54' }))
    usage.element.setAttribute('open', '')
    await usage.trigger('toggle')
    await flushPromises()
    expect(usage.text()).toContain('前台 2 次 · $0.002000')
    expect(usage.text()).toContain('后台 1 次 · 费用未知')
    expect(wrapper.get('[data-testid="answer-basis-cited"]').text()).toContain('书内原文 + 联网资料')
    await wrapper.findAll('button').find(button => button.text().includes('时间并不是刻度'))!.trigger('click')
    expect(wrapper.emitted('preview')).toEqual([[expect.objectContaining({ bookId: 7, spineIndex: 2, excerpt: '时间并不是刻度。' })]])
    expect(wrapper.findAll('button').find(button => button.text().includes('其他书的内容'))!.attributes('disabled')).toBeDefined()
  })

  it('deletes the selected book conversation after confirmation', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.url === '/books/7/chat/sessions') {
        return [{
          id: 11,
          preview: '作者如何看待时间？',
          questionCount: 1,
          createdAt: '2026-12-07T08:00:00Z',
          updatedAt: '2026-12-07T08:01:00Z',
        }]
      }
      if (config.url === '/books/7/chat/sessions/11' && config.method === 'GET') {
        return {
          id: 11,
          bookId: 7,
          createdAt: '2026-12-07T08:00:00Z',
          updatedAt: '2026-12-07T08:01:00Z',
          messages: [],
        }
      }
      if (config.url === '/books/7/chat/sessions/11' && config.method === 'DELETE') return null
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await flushPromises()
    await wrapper.get('[aria-label="删除当前对话"]').trigger('click')
    await flushPromises()

    const dialog = wrapper.get('[role="dialog"]')
    await dialog.findAll('button').find(button => button.text() === '删除')!.trigger('click')
    await flushPromises()

    expect(apiRequest).toHaveBeenCalledWith(expect.objectContaining({
      method: 'DELETE',
      url: '/books/7/chat/sessions/11',
    }))
    expect(wrapper.text()).toContain('和这本书聊点什么')
  })

  it('streams a new conversation via /agent/stream with default READ_SO_FAR spoiler-safe scope', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.url === '/books/7/chat/sessions') return []
      if (config.url === '/books/7/chat/sessions/11') {
        return {
          id: 11,
          bookId: 7,
          createdAt: '2026-12-07T08:00:00Z',
          updatedAt: '2026-12-07T08:00:00Z',
          messages: [],
        }
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })
    vi.mocked(http.post).mockResolvedValue({
      data: responseStream(
        'event:meta\ndata:{"sessionId":11,"requestId":"request-1","scopeLevel":"READ_SO_FAR","spoilerGuard":true}\n\n'
        + 'event:token\ndata:{"text":"回答"}\n\n'
        + 'event:done\ndata:{"sessionId":11,"requestId":"request-1","scopeLevel":"READ_SO_FAR","spoilerGuard":true,"content":"回答 [C1]","citations":[{"label":"C1","type":"PASSAGE","refId":3,"bookId":7,"bookTitle":"时间之书","chapterTitle":"第二章","spineIndex":2,"cfi":null,"excerpt":"原文"}],"actions":[]}\n\n',
      ),
    })

    const wrapper = mountPanel('READY', {
      spineIndex: 2,
      chapterFraction: 0.45,
      pageAnchorExcerpt: '本页锚点文本',
    })
    await flushPromises()
    expect(wrapper.find('[data-testid="spoiler-guard-badge"]').exists()).toBe(true)

    await wrapper.get('textarea').setValue('这本书讲了什么？')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    await flushPromises()

    const request = vi.mocked(http.post).mock.calls[0]!
    expect(request[0]).toBe('/agent/stream')
    expect(request[1]).toEqual(expect.objectContaining({
      requestId: expect.any(String),
      question: '这本书讲了什么？',
      scope: expect.objectContaining({
        level: 'READ_SO_FAR',
        bookId: 7,
        spineIndex: 2,
        spoilerGuard: true,
        chapterFraction: 0.45,
        pageAnchorExcerpt: '本页锚点文本',
      }),
    }))
    expect(request[1]).not.toHaveProperty('userId')
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('回答 C1')
      expect(wrapper.get('[aria-label="查看依据 C1"]').text()).toBe('C1')
      expect(wrapper.text()).toContain('原文')
    })
  })

  it('auto-submits a SELECTION scope turn when opened from HighlightPopover ask-agent and confirms proposal card', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.url === '/books/7/chat/sessions') return []
      if (config.url === '/agent/proposals/confirm') {
        return { type: 'SAVE_ANNOTATION', resourceId: 55, message: '已保存为划线批注' }
      }
      return []
    })
    vi.mocked(http.post).mockResolvedValue({
      data: responseStream(
        'event:done\ndata:{"sessionId":12,"requestId":"req-sel","scopeLevel":"SELECTION","spoilerGuard":true,"content":"丹尼斯是前文提到的飞行教官。","citations":[],"actions":[{"type":"SAVE_ANNOTATION","proposalId":null,"summary":"保存人物说明批注","payload":{"bookId":7,"cfi":"epubcfi(/6/8!/4/2:0,/6/8!/4/2:6)","quote":"丹尼斯","content":"飞行教官"}}]}\n\n',
      ),
    })

    const wrapper = mountPanel('READY', {
      spineIndex: 4,
      selectionAsk: {
        selection: {
          cfiRange: 'epubcfi(/6/8!/4/2:0,/6/8!/4/2:6)',
          quoteText: '丹尼斯',
          chapterTitle: '第四章',
          beforeContext: '上文内容',
          afterContext: '下文内容',
          x: 100,
          y: 100,
          width: 40,
          height: 20,
        },
        question: '「丹尼斯」是谁？',
        intentHint: 'WHO_IS_THIS',
        autoSend: true,
      },
    })
    await flushPromises()
    await flushPromises()

    expect(http.post).toHaveBeenCalledWith(
      '/agent/stream',
      expect.objectContaining({
        question: '「丹尼斯」是谁？',
        intentHint: 'WHO_IS_THIS',
        scope: expect.objectContaining({
          level: 'SELECTION',
          bookId: 7,
          spoilerGuard: true,
          pageAnchorExcerpt: '上文内容丹尼斯',
          selection: {
            cfi: 'epubcfi(/6/8!/4/2:0,/6/8!/4/2:6)',
            quote: '丹尼斯',
            beforeContext: '上文内容',
          },
        }),
      }),
      expect.anything(),
    )
    expect(wrapper.emitted('consumeSelectionAsk')).toHaveLength(1)
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('丹尼斯是前文提到的飞行教官。')
      expect(wrapper.get('[data-testid="book-agent-proposal"]').text()).toContain('保存人物说明批注')
    })

    await wrapper.get('[data-testid="book-agent-proposal-confirm"]').trigger('click')
    await flushPromises()
    expect(apiRequest).toHaveBeenCalledWith(expect.objectContaining({
      method: 'POST',
      url: '/agent/proposals/confirm',
      data: {
        requestId: expect.any(String),
        actionIndex: 0,
        type: 'SAVE_ANNOTATION',
        payload: {
          bookId: 7,
          cfi: 'epubcfi(/6/8!/4/2:0,/6/8!/4/2:6)',
          quote: '丹尼斯',
          content: '飞行教官',
        },
      },
    }))
    expect(wrapper.get('[data-testid="book-agent-proposal-confirmed"]').text()).toContain('已保存为划线批注')
  })

  it('selects the whole shelf without showing an unread chapter warning', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])
    const wrapper = mountPanel('READY', { spineIndex: 2 })
    await flushPromises()
    const library = wrapper.get('[data-testid="book-scope-switcher"]').findAll('button').find(b => b.text() === '联查全书架')!
    await library.trigger('click')
    expect(library.attributes('aria-checked')).toBe('true')
    expect(wrapper.text()).not.toContain('可能包含你尚未读到的章节内容')
  })

  it('switches scope to WHOLE_BOOK with spoilerGuard=false', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])
    vi.mocked(http.post).mockResolvedValue({
      data: responseStream(
        'event:done\ndata:{"sessionId":11,"requestId":"r1","scopeLevel":"WHOLE_BOOK","spoilerGuard":false,"content":"全书总结","citations":[],"actions":[]}\n\n',
      ),
    })

    const wrapper = mountPanel('READY', { spineIndex: 2 })
    await flushPromises()
    await wrapper.get('[data-testid="book-scope-switcher"]').findAll('button').find(b => b.text() === '整本书')!.trigger('click')
    expect(wrapper.find('[data-testid="spoiler-guard-badge"]').exists()).toBe(false)

    await wrapper.get('textarea').setValue('全书结构如何？')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(http.post).toHaveBeenCalledWith(
      '/agent/stream',
      expect.objectContaining({
        scope: expect.objectContaining({
          level: 'WHOLE_BOOK',
          spoilerGuard: false,
        }),
      }),
      expect.anything(),
    )
  })

  it('uses a whole-book quick prompt when WHOLE_BOOK is selected', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])
    vi.mocked(http.post).mockResolvedValue({
      data: responseStream(
        'event:done\ndata:{"sessionId":11,"requestId":"r-whole","scopeLevel":"WHOLE_BOOK","spoilerGuard":false,"content":"全书人物梳理","citations":[],"actions":[]}\n\n',
      ),
    })

    const wrapper = mountPanel('READY', { spineIndex: 2 })
    await flushPromises()
    await wrapper.get('[data-testid="book-scope-switcher"]').findAll('button').find(b => b.text() === '整本书')!.trigger('click')
    await wrapper.findAll('button').find(b => b.text() === '梳理已出场人物')!.trigger('click')
    await flushPromises()

    expect(http.post).toHaveBeenCalledWith(
      '/agent/stream',
      expect.objectContaining({
        question: expect.stringContaining('全书'),
        scope: expect.objectContaining({ level: 'WHOLE_BOOK', spoilerGuard: false }),
      }),
      expect.anything(),
    )
    expect((vi.mocked(http.post).mock.calls[0]![1] as { question: string }).question)
      .not.toContain('不剧透')
  })

  it('keeps WHOLE_BOOK scope without spoiler guard when a selection ask arrives in WHOLE_BOOK mode', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])
    vi.mocked(http.post).mockResolvedValue({
      data: responseStream(
        'event:done\ndata:{"sessionId":11,"requestId":"r-wb","scopeLevel":"WHOLE_BOOK","spoilerGuard":false,"content":"雷蒙在全书中的完整角色线。","citations":[],"actions":[]}\n\n',
      ),
    })

    const wrapper = mountPanel('READY', { spineIndex: 2 })
    await flushPromises()
    await wrapper.get('[data-testid="book-scope-switcher"]').findAll('button').find(b => b.text() === '整本书')!.trigger('click')
    expect(wrapper.text()).toContain('已切换为「整本书」范围')

    await wrapper.setProps({
      selectionAsk: {
        selection: {
          cfiRange: 'epubcfi(/6/4!/4/2:0,/6/4!/4/2:4)',
          quoteText: '雷蒙',
          chapterTitle: '第二章',
          x: 100,
          y: 100,
          width: 40,
          height: 20,
        },
        question: '「雷蒙」是谁（或指什么）？请结合上下文解释。',
        intentHint: 'WHO_IS_THIS',
        autoSend: true,
      },
    })
    await flushPromises()

    expect(http.post).toHaveBeenCalledWith(
      '/agent/stream',
      expect.objectContaining({
        scope: expect.objectContaining({
          level: 'WHOLE_BOOK',
          spoilerGuard: false,
          spineIndex: null,
          selection: expect.objectContaining({ quote: '雷蒙' }),
        }),
      }),
      expect.anything(),
    )
  })

  it('defaults external knowledge toggle on when MCP servers are enabled and allows toggling it', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.url === '/books/7/chat/sessions') return []
      if (config.url === '/agent/mcp/status') {
        return [
          { key: 'webSearch', label: 'Open WebSearch 联网', toolName: 'search_web', enabled: true, connected: false, discoveredTools: 0 },
          { key: 'tavily', label: 'Tavily 联网搜索', toolName: 'search_web_background', enabled: true, connected: false, discoveredTools: 0 },
        ]
      }
      return []
    })
    vi.mocked(http.post).mockResolvedValue({
      data: responseStream(
        'event:step\ndata:{"node":"tool:search_web","label":"联网搜索","summary":"联网搜索「存在主义」","durationMs":320}\n\n'
        + 'event:context\ndata:{"scopeLevel":"READ_SO_FAR","spoilerGuard":true,"toolCalls":1,"decisionRounds":1,"evidence":1}\n\n'
        + 'event:done\ndata:{"sessionId":11,"requestId":"r-mcp","scopeLevel":"READ_SO_FAR","spoilerGuard":true,"content":"已结合书外百科背景解答。","citations":[],"actions":[]}\n\n',
      ),
    })

    const wrapper = mountPanel('READY', { spineIndex: 2 })
    await flushPromises()
    const toggle = wrapper.get('[data-testid="external-knowledge-toggle"]')
    expect(toggle.attributes('aria-checked')).toBe('true')
    expect(toggle.attributes('title')).toContain('Open WebSearch 联网')

    await toggle.trigger('click')
    expect(toggle.attributes('aria-checked')).toBe('false')
    await toggle.trigger('click')
    expect(toggle.attributes('aria-checked')).toBe('true')

    await wrapper.get('textarea').setValue('存在主义的历史背景是什么？')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(http.post).toHaveBeenCalledWith(
      '/agent/stream',
      expect.objectContaining({
        scope: expect.objectContaining({
          allowExternalKnowledge: true,
        }),
      }),
      expect.anything(),
    )

    // Collapsible trace persists on the assistant message and expands cleanly on click
    const trace = wrapper.get('[data-testid="book-agent-trace"]')
    expect(trace.text()).toContain('已检索 1 步 · 1 条依据')
    expect(wrapper.find('[data-testid="agent-trace-timeline"]').exists()).toBe(false)
    await trace.get('[data-testid="agent-trace-toggle"]').trigger('click')
    expect(wrapper.get('[data-testid="agent-trace-timeline"]').text()).toContain('联网搜索「存在主义」')
  })

  it('retries a failed stream with the same request id', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.url === '/books/7/chat/sessions') return []
      if (config.url === '/books/7/chat/sessions/11') {
        return {
          id: 11,
          bookId: 7,
          createdAt: '2026-12-07T08:00:00Z',
          updatedAt: '2026-12-07T08:00:00Z',
          messages: [],
        }
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })
    const requestIds: string[] = []
    vi.mocked(http.post)
      .mockImplementationOnce(async (_url, body) => {
        requestIds.push((body as { requestId: string }).requestId)
        return {
          data: responseStream('event:error\ndata:{"code":504,"message":"timeout"}\n\n'),
        }
      })
      .mockImplementationOnce(async (_url, body) => {
        requestIds.push((body as { requestId: string }).requestId)
        return {
          data: responseStream(
            'event:done\ndata:{"sessionId":11,"requestId":"request-1","scopeLevel":"READ_SO_FAR","spoilerGuard":true,"content":"重试成功","citations":[],"actions":[]}\n\n',
          ),
        }
      })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.get('textarea').setValue('继续提问')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    await vi.waitFor(() => expect(http.post).toHaveBeenCalledTimes(1))
    await vi.waitFor(() => expect(wrapper.text()).toContain('生成超时'))
    expect((wrapper.get('textarea').element as HTMLTextAreaElement).disabled).toBe(true)
    await wrapper.findAll('button').find(button => button.text() === '重试')!.trigger('click')
    await flushPromises()

    expect(requestIds).toHaveLength(2)
    expect(requestIds[1]).toBe(requestIds[0])
    await vi.waitFor(() => expect(wrapper.text()).toContain('重试成功'))
  })

  it('preserves interrupted text, blocks mismatched retries and restores the question for editing', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])
    vi.mocked(http.post)
      .mockResolvedValueOnce({ data: responseStream(
        'event:token\ndata:{"text":"首段"}\n\nevent:token\ndata:{"text":"和后文"}\n\nevent:error\ndata:{"code":504,"message":"timeout"}\n\n',
      ) })
      .mockResolvedValueOnce({ data: responseStream('event:error\ndata:{"code":410,"message":"ended"}\n\n') })
    const wrapper = mountPanel('READY', { spineIndex: 2 })
    await flushPromises()
    const button = (name: string) => wrapper.findAll('button').find(b => b.text() === name)
    await wrapper.get('textarea').setValue('上次读到哪里？')
    await wrapper.get('form').trigger('submit')
    await vi.waitFor(() => expect(wrapper.get('[role="alert"]').text()).toContain('生成超时'))
    expect(wrapper.get('[data-testid="book-partial"]').text()).toBe('首段和后文')
    await button('整本书')!.trigger('click')
    expect(wrapper.text()).toContain('请恢复原范围后重试')
    expect(button('重试')).toBeUndefined()
    await button('已读防剧透')!.trigger('click')
    await button('重试')!.trigger('click')
    await vi.waitFor(() => expect(button('重新生成')).toBeDefined())
    expect(wrapper.get('[data-testid="book-partial"]').text()).toBe('首段和后文')
    await button('修改问题')!.trigger('click')
    expect(wrapper.get('textarea').element.value).toBe('上次读到哪里？')
    expect(http.post).toHaveBeenCalledTimes(2)
  })

  it('does not force the reader back to the bottom while more text arrives', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])
    let controller!: ReadableStreamDefaultController<Uint8Array>
    vi.mocked(http.post).mockResolvedValue({ data: new ReadableStream({ start(c) { controller = c } }) })
    const wrapper = mountPanel()
    await flushPromises()
    const area = wrapper.get('[data-chat-scroll]')
    Object.defineProperties(area.element, { scrollHeight: { value: 1400 }, clientHeight: { value: 400 } })
    await wrapper.get('textarea').setValue('解释')
    await wrapper.get('form').trigger('submit')
    const push = (text: string) => controller.enqueue(new TextEncoder().encode(
      'event:token\ndata:' + JSON.stringify({ text }) + '\n\n',
    ))
    push('第一段')
    await vi.waitFor(() => expect(wrapper.text()).toContain('第一段'))
    area.element.scrollTop = 140
    await area.trigger('scroll')
    push('第二段')
    await vi.waitFor(() => expect(wrapper.text()).toContain('第二段'))
    expect(area.element.scrollTop).toBe(140)
    await wrapper.findAll('button').find(b => b.text() === '回到最新')!.trigger('click')
    expect(area.element.scrollTop).toBe(1400)
    controller.close()
    await flushPromises()
    wrapper.unmount()
  })

  it('requires explicit regeneration after the server confirms a terminal failure', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])
    vi.mocked(http.post)
      .mockResolvedValueOnce({ data: responseStream('event:meta\ndata:{"sessionId":21}\n\nevent:error\ndata:{"code":504,"message":"timeout"}\n\n') })
      .mockResolvedValueOnce({ data: responseStream('event:error\ndata:{"code":410,"message":"finished"}\n\n') })
      .mockResolvedValueOnce({ data: responseStream('event:done\ndata:{"sessionId":21,"content":"已恢复","citations":[],"actions":[]}\n\n') })
    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.get('textarea').setValue('重新解释')
    await wrapper.get('form').trigger('submit')
    await vi.waitFor(() => expect(wrapper.text()).toContain('生成超时'))
    await wrapper.findAll('button').find(button => button.text() === '重试')!.trigger('click')
    await vi.waitFor(() => expect(wrapper.text()).toContain('上次生成已结束'))
    expect(http.post).toHaveBeenCalledTimes(2)
    await wrapper.findAll('button').find(button => button.text() === '重新生成')!.trigger('click')
    await vi.waitFor(() => expect(http.post).toHaveBeenCalledTimes(3))
    const requests = vi.mocked(http.post).mock.calls.map(call => call[1] as { requestId: string; sessionId?: number })
    expect(requests[1]!.requestId).toBe(requests[0]!.requestId)
    expect(requests[2]!.requestId).not.toBe(requests[0]!.requestId)
    expect(requests[2]!.sessionId).toBe(21)
  })

  it('disables new questions until the book index is ready', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])

    const wrapper = mountPanel('INDEXING')
    await flushPromises()

    expect(wrapper.text()).toContain('书籍解析完成后即可提问')
    expect(wrapper.get('textarea').attributes('disabled')).toBeDefined()
  })

  it('offers a retry-parse action when parsing failed', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])

    const wrapper = mountPanel('FAILED' as unknown as 'INDEXING')
    await flushPromises()

    const retryBtn = wrapper.get('[data-testid="book-retry-parse-btn"]')
    await retryBtn.trigger('click')
    expect(wrapper.emitted('retryParse')).toHaveLength(1)
  })
})
