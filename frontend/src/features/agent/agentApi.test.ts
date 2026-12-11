import { beforeEach, describe, expect, it, vi } from 'vitest'

import { http } from '@/shared/api/http'

import { streamReadingAgent } from './agentApi'

vi.mock('@/shared/api/http', () => ({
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

describe('streamReadingAgent', () => {
  beforeEach(() => vi.resetAllMocks())

  it('posts structured scope to /agent/stream and parses meta, step, context, token, done events', async () => {
    vi.mocked(http.post).mockResolvedValue({
      data: responseStream(
        'event:meta\ndata:{"sessionId":19,"requestId":"req-1","scopeLevel":"SELECTION","spoilerGuard":true}\n\n'
        + 'event:step\ndata:{"node":"tool_round","label":"检索与工具协同","summary":"查到首次出场","durationMs":42}\n\n'
        + 'event:context\ndata:{"scopeLevel":"SELECTION","spoilerGuard":true,"toolCalls":1,"decisionRounds":1,"evidence":2}\n\n'
        + 'event:token\ndata:{"text":"他首次出现在"}\n\n'
        + 'event:token\ndata:{"text":"第一章。[C1]"}\n\n'
        + 'event:done\ndata:{"sessionId":19,"requestId":"req-1","scopeLevel":"SELECTION","spoilerGuard":true,"content":"他首次出现在第一章。[C1]","citations":[{"label":"C1","type":"PASSAGE","refId":7,"bookId":3,"bookTitle":"夜航西飞","chapterTitle":"第一章","excerpt":"他在机库里点起灯。","cfi":null,"spineIndex":1}],"actions":[]}\n\n',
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
  })
})
