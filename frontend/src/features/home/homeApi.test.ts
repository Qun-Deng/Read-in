import { describe, expect, it, vi } from 'vitest'

const apiRequest = vi.fn()
vi.mock('@/shared/api/http', () => ({ apiRequest: (...args: unknown[]) => apiRequest(...args) }))
vi.mock('@/features/stats/statsApi', () => ({ readerTimeZone: () => 'Asia/Tokyo' }))

import { formatMinutes, getHome, todayLine } from './homeApi'

describe('homeApi', () => {
  it('asks for the desk in the reader time zone', async () => {
    apiRequest.mockResolvedValue({})
    await getHome()
    expect(apiRequest).toHaveBeenCalledWith({ method: 'GET', url: '/home', params: { tz: 'Asia/Tokyo' } })
  })

  it('formats durations and dates for the desk', () => {
    expect(formatMinutes(59)).toBe('0 分')
    expect(formatMinutes(25 * 60 + 30)).toBe('25 分')
    expect(formatMinutes(3600)).toBe('1 小时')
    expect(formatMinutes(3900)).toBe('1 小时 5 分')
    expect(todayLine(new Date(2026, 11, 7))).toBe('12 月 7 日 · 星期一')
  })
})
