import { beforeEach, describe, expect, it, vi } from 'vitest'

const apiRequest = vi.fn()
vi.mock('@/shared/api/http', () => ({ apiRequest: (...args: unknown[]) => apiRequest(...args) }))

import { getReadingHeatmap, getReadingSummary, readerTimeZone } from './statsApi'

describe('statsApi', () => {
  beforeEach(() => {
    apiRequest.mockReset().mockResolvedValue(null)
  })

  it('sends the reader time zone so the server can compute today locally', async () => {
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone
    await getReadingSummary()
    await getReadingHeatmap(365)
    expect(apiRequest).toHaveBeenNthCalledWith(1, { method: 'GET', url: '/reading/stats/summary', params: { tz } })
    expect(apiRequest).toHaveBeenNthCalledWith(2, { method: 'GET', url: '/reading/stats/heatmap', params: { days: 365, tz } })
  })

  it('omits the zone when Intl cannot resolve one', () => {
    const spy = vi.spyOn(Intl, 'DateTimeFormat').mockImplementation(() => {
      throw new Error('unsupported')
    })
    expect(readerTimeZone()).toBeUndefined()
    spy.mockRestore()
  })
})
