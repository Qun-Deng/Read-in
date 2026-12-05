<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ArrowRight, LoaderCircle } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'

import { ApiError } from '@/shared/api/api-error'

import { useAuthStore } from './auth-store'

type Mode = 'login' | 'register'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const mode = ref<Mode>('login')
const errorMessage = ref('')
const form = reactive({
  username: '',
  password: '',
  nickname: '',
})

const submitting = computed(() => auth.loading)
const submitLabel = computed(() => {
  if (submitting.value) {
    return mode.value === 'login' ? '登录中' : '创建中'
  }
  return mode.value === 'login' ? '进入书架' : '创建账号'
})

function switchMode(next: Mode): void {
  mode.value = next
  errorMessage.value = ''
}

async function submit(): Promise<void> {
  errorMessage.value = ''
  const username = form.username.trim()
  if (username.length < 3 || username.length > 20) {
    errorMessage.value = '用户名长度需要为 3 至 20 个字符'
    return
  }
  if (form.password.length < 6 || form.password.length > 32) {
    errorMessage.value = '密码长度需要为 6 至 32 个字符'
    return
  }
  if (new TextEncoder().encode(form.password).length > 72) {
    errorMessage.value = '密码的 UTF-8 长度不能超过 72 字节'
    return
  }

  try {
    if (mode.value === 'register') {
      await auth.register({
        username,
        password: form.password,
        nickname: form.nickname.trim() || undefined,
      })
    }
    await auth.login({ username, password: form.password })
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/'
    await router.replace(isSafeRedirect(redirect) ? redirect : '/')
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.message : '暂时无法完成请求'
  }
}

function isSafeRedirect(path: string): boolean {
  return path.startsWith('/') && !path.startsWith('//')
}
</script>

<template>
  <section class="w-full max-w-[430px]">
    <div class="mb-8">
      <p class="text-xs font-semibold uppercase tracking-[0.2em] text-accent-600">Reading workspace</p>
      <h1 class="mt-3 text-[34px] font-semibold tracking-[-0.035em] text-ink-950">
        {{ mode === 'login' ? '回到你的书页' : '建立你的阅读空间' }}
      </h1>
      <p class="mt-3 text-sm leading-6 text-ink-600">
        {{ mode === 'login' ? '继续上次的位置，或打开一本新书。' : '用一个账号收好书籍、进度与笔记。' }}
      </p>
    </div>

    <div class="rounded-2xl border border-ink-950/10 bg-paper-50 p-2 shadow-[0_24px_70px_rgba(24,34,29,0.09)]">
      <div class="grid grid-cols-2 rounded-xl bg-paper-100 p-1" role="tablist" aria-label="认证方式">
        <button
          v-for="option in [
            { value: 'login', label: '登录' },
            { value: 'register', label: '注册' },
          ] as const"
          :key="option.value"
          type="button"
          role="tab"
          :aria-selected="mode === option.value"
          class="focus-ring rounded-lg px-4 py-2.5 text-sm font-semibold transition"
          :class="mode === option.value ? 'bg-paper-50 text-ink-950 shadow-sm' : 'text-ink-600 hover:text-ink-950'"
          @click="switchMode(option.value)"
        >
          {{ option.label }}
        </button>
      </div>

      <form class="space-y-4 p-5 pt-6" @submit.prevent="submit">
        <label class="block">
          <span class="mb-2 block text-xs font-semibold text-ink-800">用户名</span>
          <input
            v-model="form.username"
            name="username"
            autocomplete="username"
            minlength="3"
            maxlength="20"
            required
            class="focus-ring w-full rounded-xl border border-ink-950/12 bg-white px-3.5 py-3 text-sm text-ink-950 outline-none transition placeholder:text-ink-400"
            placeholder="3 至 20 个字符"
          />
        </label>

        <label v-if="mode === 'register'" class="block">
          <span class="mb-2 block text-xs font-semibold text-ink-800">昵称 <em class="font-normal not-italic text-ink-400">可选</em></span>
          <input
            v-model="form.nickname"
            name="nickname"
            autocomplete="nickname"
            maxlength="50"
            class="focus-ring w-full rounded-xl border border-ink-950/12 bg-white px-3.5 py-3 text-sm text-ink-950 outline-none transition placeholder:text-ink-400"
            placeholder="怎么称呼你"
          />
        </label>

        <label class="block">
          <span class="mb-2 block text-xs font-semibold text-ink-800">密码</span>
          <input
            v-model="form.password"
            name="password"
            type="password"
            :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
            minlength="6"
            maxlength="32"
            required
            class="focus-ring w-full rounded-xl border border-ink-950/12 bg-white px-3.5 py-3 text-sm text-ink-950 outline-none transition placeholder:text-ink-400"
            placeholder="至少 6 个字符"
          />
        </label>

        <p v-if="errorMessage" role="alert" class="rounded-xl bg-danger-100 px-3.5 py-3 text-sm leading-5 text-[#8b3434]">
          {{ errorMessage }}
        </p>

        <button
          type="submit"
          :disabled="submitting"
          class="focus-ring flex w-full items-center justify-center gap-2 rounded-xl bg-ink-950 px-4 py-3.5 text-sm font-semibold text-paper-50 transition hover:bg-ink-800 disabled:opacity-65"
        >
          <LoaderCircle v-if="submitting" :size="17" class="animate-spin" />
          <span>{{ submitLabel }}</span>
          <ArrowRight v-if="!submitting" :size="17" />
        </button>
      </form>
    </div>
  </section>
</template>
