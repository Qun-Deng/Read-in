import { describe, expect, it } from 'vitest'

import { NAV_ITEMS } from './navigation'

describe('NAV_ITEMS', () => {
  it('has unique keys and routes', () => {
    expect(new Set(NAV_ITEMS.map((item) => item.key)).size).toBe(NAV_ITEMS.length)
    expect(new Set(NAV_ITEMS.map((item) => item.to)).size).toBe(NAV_ITEMS.length)
  })

  it('only points at absolute in-app routes', () => {
    for (const item of NAV_ITEMS) expect(item.to).toMatch(/^\/[a-z]*$/)
  })
})
