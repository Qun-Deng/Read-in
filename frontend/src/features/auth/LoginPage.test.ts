import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

import { ApiError } from '@/shared/api/api-error'
import { login, register } from './authApi'
import { useSessionStore } from './session-store'

import LoginPage from './LoginPage.vue'

vi.mock('./authApi', () => ({ login: vi.fn(), register: vi.fn() }))
const { replace } = vi.hoisted(() => ({ replace: vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ replace }) }))

describe('LoginPage', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    setActivePinia(createPinia())
  })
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

  it('blocks an empty form submit before calling the API', async () => {
    const wrapper = mount(LoginPage)

    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(wrapper.get('[role="alert"]').text()).toContain('用户名')
    expect(login).not.toHaveBeenCalled()
    expect(register).not.toHaveBeenCalled()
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

  it.each([
    ['ab', 'secret123', '用户名'],
    ['a'.repeat(21), 'secret123', '用户名'],
    ['   ', 'secret123', '用户名'],
    ['reader', 'short', '密码'],
    ['reader', 'a'.repeat(33), '密码'],
    ['reader', '      ', '密码'],
    ['reader', '书'.repeat(25), '72 字节'],
  ])('rejects invalid credentials before requesting the backend', async (username, password, message) => {
    const wrapper = mount(LoginPage)
    await wrapper.get('input[name="username"]').setValue(username)
    await wrapper.get('input[name="password"]').setValue(password)
    await wrapper.get('form').trigger('submit')
    expect(wrapper.get('[role="alert"]').text()).toContain(message)
    expect(login).not.toHaveBeenCalled()
    expect(register).not.toHaveBeenCalled()
  })

  it('registers then returns to login without storing credentials', async () => {
    vi.mocked(register).mockResolvedValue(undefined)
    const wrapper = mount(LoginPage)
    await wrapper.get('[role="tab"]:nth-child(2)').trigger('click')
    await wrapper.get('input[name="username"]').setValue('reader')
    await wrapper.get('input[name="password"]').setValue('secret123')
    await wrapper.get('input[name="nickname"]').setValue('Reader')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(register).toHaveBeenCalledWith({ username: 'reader', password: 'secret123', nickname: 'Reader' })
    expect(wrapper.get('[role="tab"]').attributes('aria-selected')).toBe('true')
    expect(wrapper.get('[role="status"]').text()).toContain('账号已创建')
    expect((wrapper.get('input[name="password"]').element as HTMLInputElement).value).toBe('')
    expect(localStorage.length).toBe(0)
  })

  it('prevents duplicate requests, preserves password bytes, and displays backend errors', async () => {
    let reject!: (error: Error) => void
    vi.mocked(login).mockReturnValue(new Promise((_, fail) => { reject = fail }))
    const wrapper = mount(LoginPage)
    await wrapper.get('input[name="username"]').setValue('reader')
    await wrapper.get('input[name="password"]').setValue(' secret123 ')
    await wrapper.get('form').trigger('submit')
    await wrapper.get('form').trigger('submit')
    expect(wrapper.get('button[type="submit"]').attributes('disabled')).toBeDefined()
    expect(login).toHaveBeenCalledTimes(1)
    expect(login).toHaveBeenCalledWith({ username: 'reader', password: ' secret123 ' })
    reject(new ApiError('用户名或密码错误', 400, 400))
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toBe('用户名或密码错误')
    expect(wrapper.get('button[type="submit"]').attributes('disabled')).toBeUndefined()
  })

  it('shows a retryable network failure', async () => {
    vi.mocked(login).mockRejectedValue(new ApiError('Network Error', 0))
    const wrapper = mount(LoginPage)
    await wrapper.get('input[name="username"]').setValue('reader')
    await wrapper.get('input[name="password"]').setValue('secret123')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('稍后重试')
  })

  it.each([false, true])('starts a session with the selected remember preference (%s)', async (remember) => {
    vi.mocked(login).mockResolvedValue({ token: 'token', userId: 1, username: 'reader', nickname: null })
    const wrapper = mount(LoginPage)
    await wrapper.get('input[name="username"]').setValue('reader')
    await wrapper.get('input[name="password"]').setValue('secret123')
    await wrapper.get('input[type="checkbox"]').setValue(remember)
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(useSessionStore().user?.username).toBe('reader')
    expect((remember ? localStorage : sessionStorage).getItem('readin.auth.token')).toBe('token')
    expect((remember ? sessionStorage : localStorage).getItem('readin.auth.token')).toBeNull()
    expect(replace).toHaveBeenCalledWith('/')
  })
})
