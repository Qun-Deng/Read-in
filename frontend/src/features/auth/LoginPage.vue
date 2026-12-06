<script setup lang="ts">
import { reactive, ref } from 'vue'
import { Eye, EyeOff } from 'lucide-vue-next'

import QuoteMarquee from './QuoteMarquee.vue'

type AuthMode = 'login' | 'register'

const mode = ref<AuthMode>('login')
const showPassword = ref(false)
const form = reactive({
  username: '',
  nickname: '',
  password: '',
})

function selectMode(next: AuthMode): void {
  mode.value = next
}
</script>

<template>
  <main class="flex h-screen w-screen overflow-hidden text-[#1A1918]">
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
              class="focus-ring relative pb-4 text-xl font-medium text-[#7A7770] transition-colors hover:text-[#1A1918]"
              :class="mode === option.value ? '!text-[#1A1918]' : ''"
              @click="selectMode(option.value)"
            >
              {{ option.label }}
              <span v-if="mode === option.value" class="absolute inset-x-0 -bottom-px h-px bg-[#1A1918]" />
            </button>
          </div>

          <form class="mt-9 space-y-6" @submit.prevent>
            <label class="block">
              <span class="sr-only">用户名</span>
              <input
                v-model="form.username"
                name="username"
                autocomplete="username"
                maxlength="20"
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
                <input type="checkbox" class="focus-ring size-3.5 accent-[#1A1918]" />
                保持登录
              </label>
            </div>

            <button
              type="submit"
              class="focus-ring flex h-12 w-full items-center justify-center rounded-md bg-[#1A1918] text-sm font-medium text-white transition-colors hover:bg-[#2C2A28]"
            >
              {{ mode === 'login' ? '登录' : '创建账号' }}
            </button>
          </form>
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
