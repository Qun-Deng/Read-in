import { describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import { listBooks } from './book-api'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

describe('book API', () => {
  it('passes paging, status and keyword filters to the backend', async () => {
    await listBooks({ page: 2, size: 10, status: 'READING', keyword: '三体' })

    expect(apiRequest).toHaveBeenCalledWith({
      method: 'GET',
      url: '/books',
      params: { page: 2, size: 10, status: 'READING', keyword: '三体' },
    })
  })
})
