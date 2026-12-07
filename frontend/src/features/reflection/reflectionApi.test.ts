import { beforeEach, describe, expect, it, vi } from 'vitest'

const apiRequest = vi.fn()
vi.mock('@/shared/api/http', () => ({ apiRequest: (...args: unknown[]) => apiRequest(...args) }))

import {
  createReflection,
  deleteReflection,
  listReflections,
  reflectionScope,
  updateReflection,
} from './reflectionApi'

describe('reflectionApi', () => {
  beforeEach(() => apiRequest.mockReset().mockResolvedValue(null))

  it('maps each call to the reflection endpoints', async () => {
    await createReflection(4, { spineIndex: 3, chapterTitle: '第三章', content: '读后' })
    await listReflections({ bookId: 4, page: 2, size: 20 })
    await updateReflection(9, '改写')
    await deleteReflection(9)
    expect(apiRequest.mock.calls.map(([config]) => config)).toEqual([
      { method: 'POST', url: '/books/4/reflections', data: { spineIndex: 3, chapterTitle: '第三章', content: '读后' } },
      { method: 'GET', url: '/reflections', params: { bookId: 4, page: 2, size: 20 } },
      { method: 'PATCH', url: '/reflections/9', data: { content: '改写' } },
      { method: 'DELETE', url: '/reflections/9' },
    ])
  })

  it('labels chapter and whole-book reflections', () => {
    expect(reflectionScope({ spineIndex: null, chapterTitle: null })).toBe('全书')
    expect(reflectionScope({ spineIndex: 3, chapterTitle: '第三章 夜航' })).toBe('第三章 夜航')
    expect(reflectionScope({ spineIndex: 3, chapterTitle: null })).toBe('第 3 节')
  })
})
