import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'

import type { PlanProposal } from './planApi'
import PlanProposalReview from './PlanProposalReview.vue'

const proposal: PlanProposal = {
  id: 11,
  requestId: 'request-id',
  kind: 'INITIAL',
  status: 'PENDING',
  basePlanId: null,
  basePlanVersion: null,
  input: {
    startDate: '2026-12-07',
    days: 7,
    dailyMinutes: 20,
    selectedBookIds: [],
  },
  draft: {
    startDate: '2026-12-07',
    endDate: '2026-12-13',
    dailyMinutes: 20,
    estimatedCharsPerMinute: 500,
    estimated: true,
    overCapacity: true,
    intensity: 'BALANCED',
    rankedBookIds: [7],
    items: [{
      bookId: 7,
      bookTitle: '窗边的时间',
      scheduledDate: '2026-12-07',
      startSpineIndex: 2,
      startChunkIndex: 4,
      endSpineIndex: 2,
      endChunkIndex: 9,
      plannedMinutes: 20,
      position: 1,
    }],
    diff: null,
  },
  explanation: null,
  expiresAt: '2099-12-07T08:30:00Z',
  confirmedAt: null,
  createdAt: '2026-12-07T08:00:00Z',
}

function mountReview(value: PlanProposal = proposal) {
  return mount(PlanProposalReview, {
    props: {
      proposal: value,
      bookTitles: { 7: '窗边的时间' },
    },
    global: {
      stubs: {
        RouterLink: true,
        PlanSchedule: true,
      },
    },
  })
}

describe('PlanProposalReview', () => {
  it('shows ranking, capacity and emits confirmation', async () => {
    const wrapper = mountReview()

    expect(wrapper.text()).toContain('窗边的时间')
    expect(wrapper.text()).toContain('当前周期未覆盖全部候选内容')
    await wrapper.findAll('button').find(button => button.text().includes('确认并启用'))!.trigger('click')
    expect(wrapper.emitted('confirm')).toHaveLength(1)
    wrapper.unmount()
  })

  it('blocks confirmation when the local deadline has passed', () => {
    const wrapper = mountReview({
      ...proposal,
      expiresAt: '2000-01-01T00:00:00Z',
    })

    expect(wrapper.text()).toContain('已过期')
    expect(wrapper.text()).not.toContain('确认并启用')
    expect(wrapper.text()).toContain('检查状态')
    wrapper.unmount()
  })
})
