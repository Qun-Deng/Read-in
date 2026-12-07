import { beforeEach, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import {
  confirmPlanProposal,
  createInitialPlanProposal,
  createReplanProposal,
  getActivePlan,
  rejectPlanProposal,
  updatePlanItem,
} from './planApi'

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

it('creates, confirms and rejects proposals with explicit long timeouts', async () => {
  vi.mocked(apiRequest).mockResolvedValue({})
  const payload = {
    requestId: 'request-id',
    startDate: '2026-12-07',
    days: 7,
    dailyMinutes: 20,
    selectedBookIds: [8],
  }

  await createInitialPlanProposal(payload)
  await createReplanProposal('replan-request')
  await confirmPlanProposal(11)
  await rejectPlanProposal(11)

  expect(apiRequest).toHaveBeenNthCalledWith(1, {
    method: 'POST',
    url: '/plans/proposals',
    data: payload,
    timeout: 60_000,
  })
  expect(apiRequest).toHaveBeenNthCalledWith(2, {
    method: 'POST',
    url: '/plans/replan-proposals',
    data: { requestId: 'replan-request' },
    timeout: 75_000,
  })
  expect(apiRequest).toHaveBeenNthCalledWith(3, {
    method: 'POST',
    url: '/plans/proposals/11/confirm',
    timeout: 30_000,
  })
  expect(apiRequest).toHaveBeenNthCalledWith(4, {
    method: 'POST',
    url: '/plans/proposals/11/reject',
  })
})
