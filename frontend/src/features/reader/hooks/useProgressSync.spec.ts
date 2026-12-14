import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent } from 'vue'

import { updateProgress } from '../readerApi'
import { useProgressSync } from './useProgressSync'

vi.mock('../readerApi', () => ({ updateProgress: vi.fn() }))

const Harness = defineComponent({
  setup() {
    return { sync: useProgressSync(7, () => 42) }
  },
  template: '<div />',
})

describe('useProgressSync', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    localStorage.clear()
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

  function open() {
    return mount(Harness, { global: { plugins: [[VueQueryPlugin, { queryClient: new QueryClient() }]] } })
  }

  it('drains a newer position even when its debounce elapsed during the first save', async () => {
    const view = open()
    let finish!: () => void
    vi.mocked(updateProgress).mockImplementationOnce(() => new Promise(resolve => {
      finish = () => resolve({ cfi: 'a', progressPercent: 1, clientUpdatedAt: new Date().toISOString() })
    }))
    view.vm.sync.schedule('a', 1, 1)
    const saving = view.vm.sync.flush()
    view.vm.sync.schedule('b', 2, 1)
    await vi.advanceTimersByTimeAsync(3200)
    finish()
    await saving
    expect(updateProgress).toHaveBeenLastCalledWith(7, expect.objectContaining({ cfi: 'b' }))
    expect(localStorage.getItem('readin.progress.42.7')).toBeNull()
    view.unmount()
  })

  it('restores a failed position on reopen with its original timestamp and ignores stale positions', async () => {
    const view = open()
    vi.mocked(updateProgress).mockRejectedValue(new Error('offline'))
    view.vm.sync.schedule('offline', 35, 5)
    await view.vm.sync.flush()
    view.unmount()
    await flushPromises()
    vi.mocked(updateProgress).mockClear()
    await vi.advanceTimersByTimeAsync(60000)
    const next = open()
    expect(next.vm.sync.restore(null)?.cfi).toBe('offline')
    expect(updateProgress).toHaveBeenCalledWith(7, expect.objectContaining({ clientUpdatedAt: '2026-12-06T08:00:00.000Z' }))
    await flushPromises()
    next.unmount()
    await flushPromises()
    const fresh = open()
    const newer = { cfi: 'other', progressPercent: 50, clientUpdatedAt: new Date().toISOString() }
    expect(fresh.vm.sync.restore(newer)).toBe(newer)
    expect(localStorage.getItem('readin.progress.42.7')).toBeNull()
    fresh.unmount()
  })

  it('bounds automatic retries and resumes on reconnect', async () => {
    const view = open()
    vi.mocked(updateProgress).mockRejectedValue(new Error('offline'))
    view.vm.sync.schedule('latest', 42, 5)
    await vi.advanceTimersByTimeAsync(120000)
    expect(updateProgress).toHaveBeenCalledTimes(4)
    expect(view.vm.sync.unsynced.value).toBe(true)
    vi.mocked(updateProgress).mockResolvedValue({ cfi: 'latest', progressPercent: 42, clientUpdatedAt: new Date().toISOString() })
    window.dispatchEvent(new Event('online'))
    await flushPromises()
    expect(updateProgress).toHaveBeenCalledTimes(5)
    expect(view.vm.sync.unsynced.value).toBe(false)
    view.unmount()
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
