import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent } from 'vue'

import { updateProgress } from '../readerApi'
import { useProgressSync } from './useProgressSync'

vi.mock('../readerApi', () => ({ updateProgress: vi.fn() }))

const Harness = defineComponent({
  setup() {
    return { sync: useProgressSync(7) }
  },
  template: '<div />',
})

describe('useProgressSync', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-12-06T08:00:00.000Z'))
    vi.mocked(updateProgress).mockResolvedValue({
      cfi: 'epubcfi(/6/12)',
      progressPercent: 55,
      spineIndex: 6,
      clientUpdatedAt: '2026-12-06T08:00:03.000Z',
    })
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('coalesces five relocations into one request with the last CFI', async () => {
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const wrapper = mount(Harness, {
      global: { plugins: [[VueQueryPlugin, { queryClient }]] },
    })

    for (let index = 1; index <= 5; index += 1) {
      wrapper.vm.sync.schedule(`epubcfi(/6/${index})`, index * 10, index)
    }

    await vi.advanceTimersByTimeAsync(2_999)
    expect(updateProgress).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    await flushPromises()

    expect(updateProgress).toHaveBeenCalledTimes(1)
    expect(updateProgress).toHaveBeenCalledWith(7, {
      cfi: 'epubcfi(/6/5)',
      progressPercent: 50,
      spineIndex: 5,
      clientUpdatedAt: '2026-12-06T08:00:00.000Z',
    })
    wrapper.unmount()
  })
})
