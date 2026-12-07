import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import { ApiError } from '@/shared/api/api-error'
import type { ProfileFacet, ReaderProfile } from './profileApi'
import ProfilePanel from './ProfilePanel.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

const preference: ProfileFacet = {
  id: 4,
  type: 'TOPIC',
  value: '社会议题',
  stance: 'LIKE',
  origin: 'EXPLICIT',
  confidence: null,
  statement: null,
  status: 'ACTIVE',
  evidence: [],
  lastObservedAt: null,
  createdAt: '2026-12-07T08:00:00Z',
  updatedAt: '2026-12-07T08:00:00Z',
}

function readerProfile(explicitPreferences: ProfileFacet[] = []): ReaderProfile {
  return {
    version: explicitPreferences.length,
    explicitPreferences,
    inferredFacets: [],
    updatedAt: '2026-12-07T08:00:00Z',
  }
}

function mountPanel() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(ProfilePanel, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
      stubs: {
        RouterLink: { props: ['to'], template: '<a><slot /></a>' },
        ConfirmModal: {
          props: ['open', 'title', 'description', 'confirmLabel', 'busy', 'error'],
          emits: ['cancel', 'confirm'],
          template: '<button v-if="open" type="button" @click="$emit(\'confirm\')">确认删除</button>',
        },
      },
    },
  })
}

describe('ProfilePanel preferences', () => {
  beforeEach(() => vi.resetAllMocks())

  it('creates a preference with only profile fields', async () => {
    let current = readerProfile()
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/profile') return current
      if (config.method === 'POST' && config.url === '/profile/preferences') {
        current = readerProfile([{ ...preference, ...config.data }])
        return current.explicitPreferences[0]
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.get('button').trigger('click')
    await wrapper.get('input[placeholder="例如：社会议题"]').setValue('  社会议题  ')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(apiRequest).toHaveBeenCalledWith({
      method: 'POST',
      url: '/profile/preferences',
      data: { type: 'TOPIC', value: '社会议题', stance: 'LIKE' },
    })
    expect(wrapper.text()).toContain('偏好已添加')
    expect(wrapper.text()).toContain('社会议题')
  })

  it('deletes an owned preference through the confirmation flow', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/profile') return readerProfile([preference])
      if (config.method === 'DELETE' && config.url === '/profile/preferences/4') {
        return { ...readerProfile(), version: 2 }
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.get('button[aria-label="删除偏好 社会议题"]').trigger('click')
    await wrapper.findAll('button').find(button => button.text() === '确认删除')!.trigger('click')
    await flushPromises()

    expect(apiRequest).toHaveBeenCalledWith({
      method: 'DELETE',
      url: '/profile/preferences/4',
    })
    expect(wrapper.text()).toContain('偏好已删除')
    expect(wrapper.text()).not.toContain('社会议题')
  })

  it('keeps the editor open when the backend rejects a duplicate', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/profile') return readerProfile([preference])
      if (config.method === 'POST' && config.url === '/profile/preferences') {
        throw new ApiError('An equivalent profile preference already exists', 409, 409)
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text().includes('新增偏好'))!.trigger('click')
    await wrapper.get('input[placeholder="例如：社会议题"]').setValue('社会议题')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('相同类型、内容和态度已经存在')
    expect(wrapper.find('form').exists()).toBe(true)
  })

  it('reuses the same request id after an in-flight refresh conflict', async () => {
    const requestIds: string[] = []
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/profile') return readerProfile()
      if (config.method === 'POST' && config.url === '/profile/refresh') {
        requestIds.push(config.data.requestId)
        throw new ApiError('Profile refresh is already in progress', 409, 409)
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    const refresh = wrapper.findAll('button').find(button => button.text().includes('刷新推断'))!
    await refresh.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('画像正在刷新')
    await wrapper.findAll('button').find(button => button.text().includes('刷新推断'))!.trigger('click')
    await flushPromises()

    expect(requestIds).toHaveLength(2)
    expect(requestIds[1]).toBe(requestIds[0])
    expect(apiRequest).toHaveBeenLastCalledWith(expect.objectContaining({
      data: { requestId: requestIds[0] },
    }))
  })
})
