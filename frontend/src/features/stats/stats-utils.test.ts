import { describe, expect, it } from 'vitest'

import { fillHeatmap, heatLevel } from './stats-utils'

describe('reading stats helpers', () => {
  it('fills missing dates in ascending local order', () => {
    const result = fillHeatmap(
      [{ date: '2026-12-05', totalSeconds: 300 }],
      7,
      new Date(2026, 11, 6, 12, 0, 0),
    )

    expect(result).toHaveLength(7)
    expect(result[0]?.date).toBe('2026-11-30')
    expect(result[5]).toMatchObject({ date: '2026-12-05', totalSeconds: 300 })
    expect(result[6]).toMatchObject({ date: '2026-12-06', totalSeconds: 0 })
  })

  it('maps durations to bounded heat levels', () => {
    expect(heatLevel(0)).toBe(0)
    expect(heatLevel(599)).toBe(1)
    expect(heatLevel(3_600)).toBe(4)
  })
})
