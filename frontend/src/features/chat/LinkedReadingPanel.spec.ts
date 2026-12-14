import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import * as api from '@/features/agent/agentApi'
import LinkedReadingPanel from './LinkedReadingPanel.vue'

vi.mock('@/features/agent/agentApi', async () => ({
  ...await vi.importActual<typeof import('@/features/agent/agentApi')>('@/features/agent/agentApi'),
  streamReadingAgent: vi.fn(), closeReadingLink: vi.fn(), confirmAgentProposal: vi.fn(),
}))

function mountPanel() {
  return mount(LinkedReadingPanel, {
    props: { origin: { bookId: 7, requestId: 'origin', excerpt: '林舟是管理员。', question: '' } },
    global: { plugins: [[VueQueryPlugin, new QueryClient()]] },
  })
}

function result(id: string, books: number[]): api.ReadingAgentDone {
  return {
    sessionId: 13, requestId: id, scopeLevel: 'LIBRARY', spoilerGuard: false, content: '联想结果',
    citations: books.map((bookId, i) => ({
      bookId, bookTitle: '作品' + bookId, chapterTitle: '开篇', spineIndex: 1, cfi: null,
      type: 'PASSAGE', label: 'C' + (i + 1), refId: i, excerpt: '一处引文',
    })), actions: [],
  }
}

const stream = vi.mocked(api.streamReadingAgent)
describe('linked reading scope', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(api.closeReadingLink).mockResolvedValue(true)
  })

  it('waits for a candidate, keeps comparison follow-ups on the selected pair and honors negative consent', async () => {
    stream.mockResolvedValueOnce(result('find', [7, 8, 9]))
      .mockResolvedValueOnce(result('compare', [7, 9]))
      .mockResolvedValueOnce(result('follow', [7, 9]))
    const panel = mountPanel()
    expect(stream).not.toHaveBeenCalled()
    await panel.findAll('button').find(b => b.text() === '允许并查找')!.trigger('click')
    await flushPromises()
    expect(panel.get('button[type=submit]').attributes('disabled')).toBeDefined()
    await panel.findAll('input[type=radio]')[1]!.setValue()
    await panel.get('input[type=checkbox]').setValue(true)
    await panel.get('input[aria-label="跨书追问"]').setValue('不用划线，只看原文')
    await panel.get('form').trigger('submit')
    await flushPromises()
    expect(stream.mock.calls[1]![0]).toMatchObject({
      replyTo: 'find', sessionId: 13, readingLink: { step: 'COMPARE', targetBookId: 9, useHighlights: false },
    })
    await panel.get('input[aria-label="跨书追问"]').setValue('结合我的划线比较一下')
    await panel.get('form').trigger('submit')
    await flushPromises()
    expect(stream.mock.calls[2]![0]).toMatchObject({
      replyTo: 'compare', sessionId: 13, readingLink: { step: 'COMPARE', targetBookId: 9, useHighlights: true },
    })
    await panel.get('input[type=checkbox]').setValue(false)
    expect(panel.text()).toContain('范围已变更')
    await panel.get('input[aria-label="跨书追问"]').setValue('整理成札记')
    await panel.get('form').trigger('submit')
    expect(stream).toHaveBeenCalledTimes(3)
    panel.unmount()
    expect(api.closeReadingLink).toHaveBeenCalledExactlyOnceWith(13)
    expect(api.confirmAgentProposal).not.toHaveBeenCalled()
  })

  it('does not let a no-evidence answer turn into a comparison or draft', async () => {
    stream.mockResolvedValueOnce(result('find', []))
    const panel = mountPanel()
    await panel.findAll('button').find(b => b.text() === '允许并查找')!.trigger('click')
    await flushPromises()
    expect(panel.find('form').exists()).toBe(false)
    expect(panel.text()).not.toContain('整理成札记')
    panel.unmount()
  })

  it('aborts and closes the temporary authorization even before the first token', async () => {
    stream.mockImplementation((_, signal, handlers) => {
      handlers.onMeta?.({sessionId: 13, requestId: 'test', scopeLevel: 'LIBRARY', spoilerGuard: false})
      return new Promise((_, reject) => signal.addEventListener('abort', () => reject(new Error('cancelled'))))
    })
    const panel = mountPanel()
    await panel.findAll('button').find(b => b.text() === '允许并查找')!.trigger('click')
    await panel.findAll('button').find(b => b.text() === '停止并返回本书')!.trigger('click')
    panel.unmount()
    expect(stream.mock.calls[0]![1].aborted).toBe(true)
    expect(api.closeReadingLink).toHaveBeenCalledExactlyOnceWith(13)
    expect(api.confirmAgentProposal).not.toHaveBeenCalled()
  })
})
