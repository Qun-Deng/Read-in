import { flushPromises } from '@vue/test-utils'
import { effectScope, type EffectScope } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { getParseStatus } from './book-api'
import { useParsePolling } from './useParsePolling'
import type { ParseJob, ParseJobStatus } from './types'

vi.mock('./book-api', () => ({ getParseStatus: vi.fn() }))

function parseJob(status: ParseJobStatus): ParseJob {
  return {
    id: 1,
    bookId: 9,
    status,
    totalChunks: 0,
    errorMessage: null,
    attemptCount: 0,
    createdAt: '2026-12-06T08:00:00Z',
    updatedAt: '2026-12-06T08:00:00Z',
  }
}

describe('useParsePolling', () => {
  let scope: EffectScope | undefined

  beforeEach(() => {
    vi.resetAllMocks()
    vi.useFakeTimers()
  })

  afterEach(() => {
    scope?.stop()
    scope = undefined
    vi.useRealTimers()
  })

  it('polls intermediate states and stops the timer after READY', async () => {
    vi.mocked(getParseStatus)
      .mockResolvedValueOnce(parseJob('PENDING'))
      .mockResolvedValueOnce(parseJob('PARSING'))
      .mockResolvedValueOnce(parseJob('READY'))

    let polling!: ReturnType<typeof useParsePolling>
    scope = effectScope()
    scope.run(() => {
      polling = useParsePolling(9, { intervalMs: 100 })
    })

    await flushPromises()
    expect(getParseStatus).toHaveBeenCalledTimes(1)
    expect(polling.status.value).toBe('PENDING')
    expect(polling.isPolling.value).toBe(true)

    await vi.advanceTimersByTimeAsync(100)
    await flushPromises()
    expect(getParseStatus).toHaveBeenCalledTimes(2)
    expect(polling.status.value).toBe('PARSING')

    await vi.advanceTimersByTimeAsync(100)
    await flushPromises()
    expect(getParseStatus).toHaveBeenCalledTimes(3)
    expect(polling.status.value).toBe('READY')
    expect(polling.isPolling.value).toBe(false)
    expect(polling.isTerminal.value).toBe(true)
    expect(vi.getTimerCount()).toBe(0)

    await vi.advanceTimersByTimeAsync(1_000)
    await flushPromises()
    expect(getParseStatus).toHaveBeenCalledTimes(3)
  })
})
