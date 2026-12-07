import { beforeEach, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import {
  createPreference,
  deletePreference,
  getProfile,
  refreshProfile,
  updatePreference,
} from './profileApi'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))
beforeEach(() => vi.resetAllMocks())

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

it('uses preference endpoints without accepting a client user id', async () => {
  const payload = { type: 'TOPIC' as const, value: '社会议题', stance: 'LIKE' as const }
  vi.mocked(apiRequest).mockResolvedValue({})

  await createPreference(payload)
  await updatePreference(8, payload)
  await deletePreference(8)

  expect(apiRequest).toHaveBeenNthCalledWith(1, {
    method: 'POST',
    url: '/profile/preferences',
    data: payload,
  })
  expect(apiRequest).toHaveBeenNthCalledWith(2, {
    method: 'PUT',
    url: '/profile/preferences/8',
    data: payload,
  })
  expect(apiRequest).toHaveBeenNthCalledWith(3, {
    method: 'DELETE',
    url: '/profile/preferences/8',
  })
})

it('refreshes with a stable request id and no user identity', async () => {
  vi.mocked(apiRequest).mockResolvedValue({})

  await refreshProfile('refresh-id')

  expect(apiRequest).toHaveBeenCalledWith({
    method: 'POST',
    url: '/profile/refresh',
    data: { requestId: 'refresh-id' },
    timeout: 45_000,
  })
})
