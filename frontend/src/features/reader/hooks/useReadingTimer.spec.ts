import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, ref } from 'vue'

import { apiRequest } from '@/shared/api/http'
import { buildSessionPayload, useReadingTimer } from './useReadingTimer'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

const originalVisibility = Object.getOwnPropertyDescriptor(document, 'visibilityState')
let wrapper: ReturnType<typeof mount> | null = null

function mountTimer() {
  const active = ref(true)
  wrapper = mount(defineComponent({
    setup() {
      useReadingTimer(9, active)
      return () => h('div')
    },
  }))
}

function setVisibility(value: DocumentVisibilityState): void {
  Object.defineProperty(document, 'visibilityState', {
    configurable: true,
    value,
  })
}

describe('useReadingTimer', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-12-06T08:00:00.000Z'))
    vi.mocked(apiRequest).mockResolvedValue({})
    setVisibility('visible')
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = null
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
    if (originalVisibility) Object.defineProperty(document, 'visibilityState', originalVisibility)
    vi.useRealTimers()
  })

  it('flushes 60 seconds of active reading through the API', async () => {
    mountTimer()
    await vi.advanceTimersByTimeAsync(60_000)
    await flushPromises()

    expect(apiRequest).toHaveBeenCalledTimes(1)
    expect(apiRequest).toHaveBeenCalledWith({
      method: 'POST',
      url: '/books/9/sessions',
      data: expect.objectContaining({
        durationSeconds: 60,
        timezoneOffsetMinutes: expect.any(Number),
      }),
    })
  })

  it('stops accumulating after five minutes without activity', async () => {
    mountTimer()
    await vi.advanceTimersByTimeAsync(5 * 60_000)
    await flushPromises()
    const callsAtIdleBoundary = vi.mocked(apiRequest).mock.calls.length
    expect(callsAtIdleBoundary).toBeGreaterThan(0)

    await vi.advanceTimersByTimeAsync(60_000)
    await flushPromises()
    expect(apiRequest).toHaveBeenCalledTimes(callsAtIdleBoundary)
  })

  it('uses authenticated keepalive fetch when the page becomes hidden', async () => {
    localStorage.setItem('readin.auth.token', 'reader-token')
    const fetchMock = vi.fn().mockResolvedValue({})
    vi.stubGlobal('fetch', fetchMock)
    mountTimer()
    await vi.advanceTimersByTimeAsync(10_000)

    setVisibility('hidden')
    document.dispatchEvent(new Event('visibilitychange'))
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(fetchMock).toHaveBeenCalledWith('/api/books/9/sessions', expect.objectContaining({
      method: 'POST',
      keepalive: true,
      headers: expect.objectContaining({
        Authorization: 'Bearer reader-token',
        'Content-Type': 'application/json',
      }),
      body: expect.stringContaining('"durationSeconds":10'),
    }))
    expect(apiRequest).not.toHaveBeenCalled()
  })

  it('reports the browser offset at the session time', () => {
    vi.spyOn(Date.prototype, 'getTimezoneOffset').mockReturnValue(-480)

    const payload = buildSessionPayload(
      120,
      new Date('2026-12-06T08:00:00.000Z'),
      '00000000-0000-4000-8000-000000000001',
    )

    expect(payload.timezoneOffsetMinutes).toBe(480)
    expect(payload.startedAt).toBe('2026-12-06T07:58:00.000Z')
  })
})
