import { describe, expect, it } from 'vitest'

import { consumeSse, type SseEvent } from './sse'

describe('consumeSse', () => {
  it('parses events split across transport chunks', async () => {
    const encoder = new TextEncoder()
    const response = new Response(
      new ReadableStream({
        start(controller) {
          controller.enqueue(encoder.encode('event: token\ndata: {"text":"你'))
          controller.enqueue(encoder.encode('好"}\n\nid: 2\ndata: done\n\n'))
          controller.close()
        },
      }),
      { headers: { 'Content-Type': 'text/event-stream' } },
    )
    const events: SseEvent[] = []

    await consumeSse(response, (event) => events.push(event))

    expect(events).toEqual([
      { event: 'token', data: '{"text":"你好"}' },
      { event: 'message', data: 'done', id: '2' },
    ])
  })

  it('ignores comments and an empty stream', async () => {
    const response = new Response(new ReadableStream({ start: (controller) => controller.close() }))
    const events: SseEvent[] = []

    await consumeSse(response, (event) => events.push(event))

    expect(events).toEqual([])
  })
})
