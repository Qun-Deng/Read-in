import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'

import LoginPage from './LoginPage.vue'

describe('LoginPage', () => {
  it('switches between the visual login and registration samples', async () => {
    const wrapper = mount(LoginPage)

    expect(wrapper.get('h1').text()).toBe('重新回到书页之间')
    expect(wrapper.find('input[name="nickname"]').exists()).toBe(false)

    await wrapper.get('[role="tab"]:nth-child(2)').trigger('click')

    expect(wrapper.get('h1').text()).toBe('留一处安静给自己')
    expect(wrapper.find('input[name="nickname"]').exists()).toBe(true)
  })

  it('toggles password visibility', async () => {
    const wrapper = mount(LoginPage)
    const password = wrapper.get('input[name="password"]')

    expect(password.attributes('type')).toBe('password')
    await wrapper.get('button[aria-label="显示密码"]').trigger('click')
    expect(password.attributes('type')).toBe('text')
  })
})
