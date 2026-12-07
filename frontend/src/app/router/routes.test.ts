import { describe, expect, it } from 'vitest'

import { router } from './index'

describe('legacy routes', () => {
  it('sends the old profile page to settings preferences', async () => {
    await router.push('/profile')
    expect(router.currentRoute.value.path).toBe('/settings')
    expect(router.currentRoute.value.hash).toBe('#preferences')
  })

  it('sends the old plan tab and plan page to 阅读进程', async () => {
    await router.push('/profile?tab=plan')
    expect(router.currentRoute.value.fullPath).toBe('/progress')
    await router.push('/settings')
    await router.push('/plan')
    expect(router.currentRoute.value.fullPath).toBe('/progress')
  })

  it('sends the old stats page to the statistics tab', async () => {
    await router.push('/stats')
    expect(router.currentRoute.value.fullPath).toBe('/progress?tab=stats')
  })

  it('sends the retired notes page to the bookshelf', async () => {
    await router.push('/notes')
    expect(router.currentRoute.value.fullPath).toBe('/books')
  })

  it('sends the retired echoes page to 互文图谱', async () => {
    await router.push('/echoes?status=SAVED')
    expect(router.currentRoute.value.fullPath).toBe('/graph')
  })
})
