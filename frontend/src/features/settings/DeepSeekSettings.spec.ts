import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import DeepSeekSettings from './DeepSeekSettings.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

describe('DeepSeekSettings', () => {
  beforeEach(() => {
    vi.resetAllMocks()
  })

  it('loads default status and enables DeepSeek with a personal key', async () => {
    vi.mocked(apiRequest)
      .mockResolvedValueOnce({ enabled: false, model: 'deepseek-flash', keySuffix: null })
      .mockResolvedValueOnce({ enabled: true, model: 'deepseek-v4-pro', keySuffix: '9876' })

    const wrapper = mount(DeepSeekSettings)
    await flushPromises()

    expect(wrapper.text()).toContain('系统默认模型')
    const submit = wrapper.get('button:not([type="button"])')
    expect((submit.element as HTMLButtonElement).disabled).toBe(true)

    await wrapper.get('select').setValue('deepseek-v4-pro')
    await wrapper.get('input[type="password"]').setValue('sk-deepseek-personal-key-9876')
    expect((submit.element as HTMLButtonElement).disabled).toBe(false)

    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(apiRequest).toHaveBeenLastCalledWith({
      method: 'PUT',
      url: '/settings/deepseek',
      data: { model: 'deepseek-v4-pro', apiKey: 'sk-deepseek-personal-key-9876' },
    })
    expect(wrapper.text()).toContain('DeepSeek · deepseek-v4-pro')
    expect(wrapper.text()).toContain('DeepSeek 配置已保存')
    expect((wrapper.get('input[type="password"]').element as HTMLInputElement).value).toBe('')
  })

  it('allows switching model without re-entering key and removing the key', async () => {
    vi.mocked(apiRequest)
      .mockResolvedValueOnce({ enabled: true, model: 'deepseek-flash', keySuffix: '1234' })
      .mockResolvedValueOnce({ enabled: true, model: 'deepseek-v4-pro', keySuffix: '1234' })
      .mockResolvedValueOnce(null)

    const wrapper = mount(DeepSeekSettings)
    await flushPromises()

    expect(wrapper.get('input[type="password"]').attributes('placeholder')).toContain('1234')
    await wrapper.get('select').setValue('deepseek-v4-pro')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(apiRequest).toHaveBeenNthCalledWith(2, {
      method: 'PUT',
      url: '/settings/deepseek',
      data: { model: 'deepseek-v4-pro', apiKey: null },
    })

    const removeButton = wrapper.findAll('button[type="button"]').find((b) => b.text().includes('移除密钥'))!
    await removeButton.trigger('click')
    await flushPromises()

    expect(apiRequest).toHaveBeenNthCalledWith(3, {
      method: 'DELETE',
      url: '/settings/deepseek',
    })
    expect(wrapper.text()).toContain('系统默认模型')
    expect(wrapper.text()).toContain('密钥已移除，已恢复系统模型')
  })

  it('shows retry state when loading fails', async () => {
    vi.mocked(apiRequest)
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValueOnce({ enabled: false, model: 'deepseek-flash', keySuffix: null })

    const wrapper = mount(DeepSeekSettings)
    await flushPromises()

    expect(wrapper.text()).toContain('无法读取模型设置')
    await wrapper.get('button').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('系统默认模型')
  })
})
