import { beforeEach, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import { getActivePlan, updatePlanItem } from './planApi'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))
beforeEach(() => vi.resetAllMocks())

it('loads the authenticated active plan', async () => {
  vi.mocked(apiRequest).mockResolvedValue(null)

  await getActivePlan()

  expect(apiRequest).toHaveBeenCalledWith({
    method: 'GET',
    url: '/plans/active',
  })
})

it('updates only the plan item status', async () => {
  vi.mocked(apiRequest).mockResolvedValue({ id: 3, status: 'COMPLETED' })

  await updatePlanItem(3, 'COMPLETED')

  expect(apiRequest).toHaveBeenCalledWith({
    method: 'PATCH',
    url: '/plan-items/3',
    data: { status: 'COMPLETED' },
  })
})
