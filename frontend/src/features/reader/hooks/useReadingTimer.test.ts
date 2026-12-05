import { describe, expect, it } from 'vitest'

import { buildSessionPayload, localDate } from './useReadingTimer'

describe('reading timer payload', () => {
  it('uses the local calendar date and caps a session at two hours', () => {
    const now = new Date(2026, 11, 5, 23, 30, 0)
    const payload = buildSessionPayload(9_000, now, '00000000-0000-0000-0000-000000000001')

    expect(payload.durationSeconds).toBe(7_200)
    expect(localDate(new Date(payload.startedAt))).toBe('2026-12-05')
    expect(payload.clientSessionId).toBe('00000000-0000-0000-0000-000000000001')
  })
})
