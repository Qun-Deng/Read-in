import { beforeEach, describe, expect, it, vi } from 'vitest'

import { ApiError } from '@/shared/api/api-error'
import { apiRequest } from '@/shared/api/http'

import { bookApi } from './book-api'

vi.mock('@/shared/api/http', () => ({
  apiRequest: vi.fn(),
}))

describe('book API', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset()
  })

  it('treats a missing parse job as a normal empty state', async () => {
    vi.mocked(apiRequest).mockRejectedValue(new ApiError('Parse job not found', 404))

    await expect(bookApi.parseStatus(7)).resolves.toBeNull()
  })

  it('does not hide non-404 parse failures', async () => {
    vi.mocked(apiRequest).mockRejectedValue(new ApiError('Unauthorized', 401))

    await expect(bookApi.parseStatus(7)).rejects.toMatchObject({ code: 401 })
  })
})
