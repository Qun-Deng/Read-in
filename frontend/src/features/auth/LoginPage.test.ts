import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'

import LoginPage from './LoginPage.vue'

describe('LoginPage', () => {
  it('switches between the visual login and registration samples', async () => {
    const wrapper = mount(LoginPage)

    expect(wrapper.get('button[type="submit"]').text()).toBe('登录')
    expect(wrapper.find('input[name="nickname"]').exists()).toBe(false)

    await wrapper.get('[role="tab"]:nth-child(2)').trigger('click')

    expect(wrapper.get('button[type="submit"]').text()).toBe('创建账号')
    expect(wrapper.find('input[name="nickname"]').exists()).toBe(true)
  })

  it('toggles password visibility', async () => {
    const wrapper = mount(LoginPage)
    const password = wrapper.get('input[name="password"]')

    expect(password.attributes('type')).toBe('password')
    await wrapper.get('button[aria-label="显示密码"]').trigger('click')
    expect(password.attributes('type')).toBe('text')
  })

  it('preserves form values and input constraints when switching modes', async () => {
    const wrapper = mount(LoginPage)
    await wrapper.get('input[name="username"]').setValue('reader')
    await wrapper.get('input[name="password"]').setValue('sample-password')
    await wrapper.get('[role="tab"]:nth-child(2)').trigger('click')
    expect((wrapper.get('input[name="username"]').element as HTMLInputElement).value).toBe('reader')
    expect((wrapper.get('input[name="password"]').element as HTMLInputElement).value).toBe('sample-password')
    expect(wrapper.get('input[name="password"]').attributes('autocomplete')).toBe('new-password')
    expect(wrapper.get('input[name="username"]').attributes('maxlength')).toBe('20')
    expect(wrapper.get('input[name="nickname"]').attributes('maxlength')).toBe('50')
    expect(wrapper.get('input[name="password"]').attributes('maxlength')).toBe('32')
  })
})
