<script setup lang="ts">
import { reactive, ref } from 'vue'
import { Eye, EyeOff, LoaderCircle } from 'lucide-vue-next'
import { useRouter } from 'vue-router'

import { ApiError } from '@/shared/api/api-error'
import { login, register } from './authApi'
import { useSessionStore } from './session-store'
import QuoteMarquee from './QuoteMarquee.vue'

type AuthMode = 'login' | 'register'

const mode = ref<AuthMode>('login')
const showPassword = ref(false)
const remember = ref(false)
const session = useSessionStore()
const router = useRouter()
const submitting = ref(false)
const errorMessage = ref('')
const successMessage = ref('')
const form = reactive({
  username: '',
  nickname: '',
  password: '',
})

function selectMode(next: AuthMode): void {
  if (submitting.value) return
  mode.value = next
  errorMessage.value = ''
  successMessage.value = ''
}

function validate(): string {
  if (!form.username.trim() || form.username.length < 3 || form.username.length > 20) {
    return '用户名需为 3–20 个字符'
  }
  if (!form.password.trim() || form.password.length < 6 || form.password.length > 32) {
    return '密码需为 6–32 个字符'
  }
  if (new TextEncoder().encode(form.password).length > 72) {
    return '密码的 UTF-8 编码长度不能超过 72 字节'
  }
  if (mode.value === 'register' && form.nickname.length > 50) {
    return '昵称不能超过 50 个字符'
  }
  return ''
}

async function submit(): Promise<void> {
  if (submitting.value) return
  successMessage.value = ''
  errorMessage.value = validate()
  if (errorMessage.value) return

  submitting.value = true
  try {
    const credentials = { username: form.username, password: form.password }
    if (mode.value === 'register') {
      await register({ ...credentials, nickname: form.nickname || undefined })
      mode.value = 'login'
      form.password = ''
      showPassword.value = false
      successMessage.value = '账号已创建，请登录'
    } else {
      const response = await login(credentials)
      session.start(response, remember.value)
      form.password = ''
      await router.replace(session.afterLogin())
    }
  } catch (error) {
    errorMessage.value = error instanceof ApiError && error.code !== 0
      ? error.userMessage
      : '暂时无法连接服务，请稍后重试'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <main class="flex h-screen min-w-[1024px] overflow-hidden text-[#1A1918]">
    <div class="h-full w-[58%] min-w-0">
      <QuoteMarquee />
    </div>

    <section class="h-full w-[42%] min-w-0 overflow-y-auto border-l border-[#E5E2DC] bg-[#FCFBF9] px-12" aria-label="登录与注册">
      <div class="flex min-h-full items-center justify-center py-12">
        <div class="min-h-[440px] w-full max-w-[340px]">
          <div class="flex gap-9 border-b border-[#E5E2DC]" role="tablist" aria-label="认证方式">
            <button
              v-for="option in [
                { value: 'login', label: '登录' },
                { value: 'register', label: '注册' },
              ] as const"
              :key="option.value"
              type="button"
              role="tab"
              :aria-selected="mode === option.value"
              :disabled="submitting"
              class="focus-ring relative pb-4 text-xl font-medium text-[#7A7770] transition-colors hover:text-[#1A1918]"
              :class="mode === option.value ? '!text-[#1A1918]' : ''"
              @click="selectMode(option.value)"
            >
              {{ option.label }}
              <span v-if="mode === option.value" class="absolute inset-x-0 -bottom-px h-px bg-[#1A1918]" />
            </button>
          </div>

          <form class="mt-9 space-y-6" novalidate :aria-busy="submitting" aria-describedby="auth-feedback" @submit.prevent="submit">
            <label class="block">
              <span class="sr-only">用户名</span>
              <input
                v-model="form.username"
                name="username"
                autocomplete="username"
                maxlength="20"
                :disabled="submitting"
                class="auth-input"
                placeholder="用户名"
              />
            </label>

            <label v-if="mode === 'register'" class="block">
              <span class="sr-only">昵称（可选）</span>
              <input
                v-model="form.nickname"
                name="nickname"
                autocomplete="nickname"
                maxlength="50"
                :disabled="submitting"
                class="auth-input"
                placeholder="昵称（可选）"
              />
            </label>

            <label class="block">
              <span class="sr-only">密码</span>
              <span class="relative block">
                <input
                  v-model="form.password"
                  :type="showPassword ? 'text' : 'password'"
                  name="password"
                  :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
                  maxlength="32"
                  :disabled="submitting"
                  class="auth-input pr-11"
                  placeholder="密码"
                />
                <button
                  type="button"
                  class="focus-ring absolute right-2 top-1/2 grid size-8 -translate-y-1/2 place-items-center rounded text-[#7A7770] transition-colors hover:bg-[#F3F1EC] hover:text-[#1A1918]"
                  :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                  :title="showPassword ? '隐藏密码' : '显示密码'"
                  @click="showPassword = !showPassword"
                >
                  <EyeOff v-if="showPassword" :size="17" aria-hidden="true" />
                  <Eye v-else :size="17" aria-hidden="true" />
                </button>
              </span>
            </label>

            <div class="pt-1">
              <label class="flex w-fit items-center gap-2.5 text-xs text-[#7A7770]">
                <input v-model="remember" :disabled="submitting" type="checkbox" class="focus-ring size-3.5 accent-[#1A1918]" />
                保持登录
              </label>
            </div>

            <button
              type="submit"
              :disabled="submitting"
              class="focus-ring flex h-12 w-full items-center justify-center gap-2 rounded-md bg-[#1A1918] text-sm font-medium text-white transition-colors hover:bg-[#2C2A28] disabled:opacity-60"
            >
              <LoaderCircle v-if="submitting" :size="16" class="motion-safe:animate-spin" aria-hidden="true" />
              {{ submitting ? '提交中' : mode === 'login' ? '登录' : '创建账号' }}
            </button>
          </form>
          <div id="auth-feedback" class="mt-4 min-h-10 text-xs leading-5">
            <p v-if="errorMessage" role="alert" class="text-[#8B4940]">{{ errorMessage }}</p>
            <p v-if="successMessage" role="status" class="text-[#7A7770]">{{ successMessage }}</p>
          </div>
        </div>
      </div>
    </section>
  </main>
</template>

<style scoped>
.auth-input {
  display: block;
  width: 100%;
  height: 48px;
  border: 1px solid #E5E2DC;
  border-radius: 4px;
  background: transparent;
  padding-inline-start: 14px;
  font-size: 14px;
  transition: border-color 160ms;
}

.auth-input::placeholder {
  color: #7A7770;
}

.auth-input:focus {
  outline: 1px solid #1A1918;
  outline-offset: -1px;
  border-color: #1A1918;
}
</style>
