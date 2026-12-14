import { describe, expect, it } from 'vitest'

import { router } from './index'

describe('legacy routes', () => {
  it('keeps the missing URL on a dedicated not-found page', async () => {
    await router.push('/missing-page')
    expect(router.currentRoute.value.name).toBe('not-found')
    expect(router.currentRoute.value.path).toBe('/missing-page')
  })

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

  it.each(['/graph', '/echoes?status=SAVED'])('opens the library graph from %s', async (path) => {
    await router.push(path)
    expect(router.currentRoute.value.fullPath).toBe('/progress?tab=graph')
  })

  it.each([
    ['/reflections', '/books'],
    ['/reflections?bookId=4', '/books/4?tab=reflections'],
    ['/reflections?bookId=invalid', '/books'],
  ])('redirects %s to its reading context', async (path, expected) => {
    await router.push(path)
    expect(router.currentRoute.value.fullPath).toBe(expected)
  })
})
