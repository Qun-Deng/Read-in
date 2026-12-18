import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest, http } from '@/shared/api/http'
import { traceStepsToAgentSteps } from '@/features/assistant/assistantApi'
import { confirmEdited } from '@/features/reflection/reflectionApi'

import { confirmAgentProposal, formatTurnUsage, streamReadingAgent } from './agentApi'

vi.mock('@/shared/api/http', () => ({
  http: { post: vi.fn() },
  apiRequest: vi.fn(),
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

describe('streamReadingAgent', () => {
  beforeEach(() => vi.resetAllMocks())

  it('keeps internal nodes out of live and reopened traces and matches receipts by the original index', async () => {
    const nodes = ['plan:coverage', 'claim:bound', 'fact:AMBIGUOUS', 'compare:left', 'tool:search_passages']
    const actions = [{ type: 'GRAPH_LINK' }, { type: 'DRAFT_REFLECTION', payload: { content: '原文' } }]
    const receipt = { type: 'DRAFT_REFLECTION', resourceId: 42, message: '已保存' }
    vi.mocked(http.post).mockResolvedValue({
      data: responseStream(nodes.map(node => `event:step\ndata:${JSON.stringify({ node })}\n\n`).join('')
        + 'event:done\ndata:' + JSON.stringify({ actions, actionReceipts: { 1: receipt } }) + '\n\n'),
    })
    const live: string[] = []
    const done = await streamReadingAgent({ question: '札记', requestId: 'original', scope: { level: 'LIBRARY' } },
      new AbortController().signal, { onText: vi.fn(), onStep: s => live.push(s.node) })
    const history = traceStepsToAgentSteps(nodes.map((nodeName, stepIndex) => ({ nodeName, stepIndex, summary: '', durationMs: 0 })))
    expect(live).toEqual(['tool:search_passages'])
    expect(history.map(step => step.node)).toEqual(live)
    expect(done.actions[0]?.receipt).toBeUndefined()
    expect(done.actions[1]).toEqual({ ...actions[1], receipt })
  })

  it('rejects unbound cards and keeps the original payload when submitting an edit', async () => {
    const payload = { bookId: 1, content: '原稿' }
    await expect(confirmAgentProposal('DRAFT_REFLECTION', payload, '', 0)).rejects.toThrow()
    await expect(confirmAgentProposal('DRAFT_REFLECTION', payload, 'id', -1)).rejects.toThrow()
    await expect(confirmEdited('id', 0.5, payload, '编辑')).rejects.toThrow()
    await expect(confirmEdited('id', 1, payload, '  ')).rejects.toThrow()
    expect(apiRequest).not.toHaveBeenCalled()
    vi.mocked(apiRequest).mockResolvedValue({ type: 'DRAFT_REFLECTION', resourceId: 7, message: '已保存' })
    await confirmEdited('id', 1, payload, '编辑')
    expect(apiRequest).toHaveBeenCalledWith({
      method: 'POST', url: '/agent/proposals/confirm',
      data: { type: 'DRAFT_REFLECTION', requestId: 'id', actionIndex: 1, payload, editedContent: '编辑' },
    })
  })

  it('notifies the server once on explicit stop and never treats an interrupted answer as done', async () => {
    const controller = new AbortController()
    vi.mocked(http.post).mockResolvedValue({ data: new ReadableStream() })
    vi.mocked(apiRequest).mockResolvedValue({ state: 'CANCELLING' })
    const result = streamReadingAgent({ question: '问题', requestId: 'turn', scope: { level: 'LIBRARY' } },
      controller.signal, { onText: vi.fn() })
    await Promise.resolve()
    controller.abort()
    await expect(result).rejects.toMatchObject({ name: 'AbortError' })
    expect(apiRequest).toHaveBeenCalledExactlyOnceWith({ method: 'POST', url: '/agent/requests/turn/cancel' })
  })

  it('posts structured scope to /agent/stream and parses meta, step, context, token, done events', async () => {
    vi.mocked(http.post).mockResolvedValue({
      data: responseStream(
        'event:meta\ndata:{"sessionId":19,"requestId":"req-1","scopeLevel":"SELECTION","spoilerGuard":true}\n\n'
        + 'event:step\ndata:{"node":"tool_round","label":"检索与工具协同","summary":"查到首次出场","durationMs":42}\n\n'
        + 'event:context\ndata:{"scopeLevel":"SELECTION","spoilerGuard":true,"toolCalls":1,"decisionRounds":1,"evidence":2}\n\n'
        + 'event:token\ndata:{"text":"他首次出现在"}\n\n'
        + 'event:token\ndata:{"text":"第一章。[C1]"}\n\n'
        + 'event:done\ndata:{"sessionId":19,"requestId":"req-1","scopeLevel":"SELECTION","spoilerGuard":true,"content":"他首次出现在第一章。[C1]","citations":[{"label":"C1","type":"PASSAGE","refId":7,"bookId":3,"bookTitle":"夜航西飞","chapterTitle":"第一章","excerpt":"他在机库里点起灯。","cfi":null,"spineIndex":1}],"actions":[],"usage":{"runId":42,"model":"gpt-4o-mini","promptTokens":300,"completionTokens":80,"totalTokens":380,"costUsd":0.0001,"durationMs":840,"fallbackUsed":false}}\n\n',
      ),
    })

    const metas: unknown[] = []
    const steps: unknown[] = []
    const contexts: unknown[] = []
    let streamed = ''

    const done = await streamReadingAgent(
      {
        requestId: 'req-1',
        question: '这是谁？',
        intentHint: 'WHO_IS_THIS',
        scope: {
          level: 'SELECTION',
          bookId: 3,
          spineIndex: 4,
          spoilerGuard: true,
          selection: {
            quote: '丹尼斯',
            cfi: 'epubcfi(/6/8)',
            beforeContext: '上文',
            afterContext: '下文',
          },
        },
      },
      new AbortController().signal,
      {
        onMeta: (m) => metas.push(m),
        onStep: (s) => steps.push(s),
        onContext: (c) => contexts.push(c),
        onText: (t) => { streamed += t },
      },
    )

    expect(http.post).toHaveBeenCalledWith(
      '/agent/stream',
      expect.objectContaining({
        requestId: 'req-1',
        question: '这是谁？',
        intentHint: 'WHO_IS_THIS',
        scope: expect.objectContaining({
          level: 'SELECTION',
          bookId: 3,
          spoilerGuard: true,
        }),
      }),
      expect.objectContaining({ responseType: 'stream' }),
    )
    expect(metas).toHaveLength(1)
    expect(steps).toHaveLength(1)
    expect(contexts).toHaveLength(1)
    expect(streamed).toBe('他首次出现在第一章。[C1]')
    expect(done.content).toBe('他首次出现在第一章。[C1]')
    expect(done.citations).toHaveLength(1)
    expect(done.usage?.model).toBe('gpt-4o-mini')
    expect(done.usage?.totalTokens).toBe(380)
  })

  it('formats turn usage metadata for LLM calls, fallback runs, and direct zero-LLM answers', () => {
    expect(formatTurnUsage({
      model: 'unknown', totalTokens: null, promptTokens: null, completionTokens: null, durationMs: 0,
    })).toBe('unknown · 用量未知')
    expect(formatTurnUsage({
      model: 'gpt-4o-mini',
      promptTokens: 800,
      completionTokens: 220,
      totalTokens: 1020,
      costUsd: 0.0004,
      durationMs: 1240,
      fallbackUsed: true,
    })).toBe('gpt-4o-mini · 1,020 tok · $0.0004 · 1.2s · 已降级')

    expect(formatTurnUsage({
      model: 'direct-stats',
      promptTokens: 0,
      completionTokens: 0,
      totalTokens: 0,
      costUsd: 0,
      durationMs: 18,
      fallbackUsed: false,
    })).toBe('直答 · 0 tok · 18ms')
  })
})
