import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest, http } from '@/shared/api/http'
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

function mountPanel(parseStatus: 'READY' | 'INDEXING' = 'READY') {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(BookChatPanel, {
    props: { bookId: 7, parseStatus },
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
    },
  })
}

describe('BookChatPanel', () => {
  beforeEach(() => vi.resetAllMocks())

  it('loads the latest conversation and renders verified citations', async () => {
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
    expect(wrapper.text()).toContain('时间来自记忆。[C1]')
    expect(wrapper.text()).toContain('时间并不是刻度。')
    await wrapper.findAll('button').find(button => button.text().includes('时间并不是刻度'))!.trigger('click')
    expect(wrapper.emitted('jump')).toEqual([[2]])
  })

  it('streams a new conversation and submits only question context', async () => {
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
        'event:meta\ndata:{"sessionId":11,"requestId":"request-1"}\n\n'
        + 'event:token\ndata:{"text":"回答"}\n\n'
        + 'event:done\ndata:{"sessionId":11,"requestId":"request-1","answer":"回答 [C1]","citations":[{"label":"C1","chunkId":3,"chapterTitle":"第二章","spineIndex":2,"chunkIndex":4,"excerpt":"原文"}]}\n\n',
      ),
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.get('textarea').setValue('这本书讲了什么？')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    await flushPromises()

    const request = vi.mocked(http.post).mock.calls[0]
    expect(request[0]).toBe('/books/7/chat/stream')
    expect(request[1]).toEqual(expect.objectContaining({
      requestId: expect.any(String),
      question: '这本书讲了什么？',
    }))
    expect(request[1]).not.toHaveProperty('userId')
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('回答 [C1]')
      expect(wrapper.text()).toContain('原文')
    })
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
            'event:done\ndata:{"sessionId":11,"requestId":"request-1","answer":"重试成功","citations":[]}\n\n',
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

  it('disables new questions until the book index is ready', async () => {
    vi.mocked(apiRequest).mockResolvedValue([])

    const wrapper = mountPanel('INDEXING')
    await flushPromises()

    expect(wrapper.text()).toContain('书籍解析完成后即可提问')
    expect(wrapper.get('textarea').attributes('disabled')).toBeDefined()
  })
})
