import { expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import { getProfile } from './profileApi'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

it('loads the authenticated reader profile without client user identity', async () => {
  vi.mocked(apiRequest).mockResolvedValue({
    version: 3,
    explicitPreferences: [],
    inferredFacets: [],
    updatedAt: '2026-12-07T08:00:00Z',
  })

  await getProfile()

  expect(apiRequest).toHaveBeenCalledWith({
    method: 'GET',
    url: '/profile',
  })
})
