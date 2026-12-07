import { describe, expect, it } from 'vitest'

import { router } from './index'

describe('legacy routes', () => {
  it('sends the old profile page to settings preferences', async () => {
    await router.push('/profile')
    expect(router.currentRoute.value.path).toBe('/settings')
    expect(router.currentRoute.value.hash).toBe('#preferences')
  })

  it('sends the old plan tab to the plan page', async () => {
    await router.push('/profile?tab=plan')
    expect(router.currentRoute.value.path).toBe('/plan')
  })
})
