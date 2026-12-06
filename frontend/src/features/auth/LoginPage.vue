<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ArrowRight, Eye, EyeOff } from 'lucide-vue-next'

import QuoteMarquee from './QuoteMarquee.vue'

type AuthMode = 'login' | 'register'

const mode = ref<AuthMode>('login')
const showPassword = ref(false)
const form = reactive({
  username: '',
  nickname: '',
  password: '',
})

const title = computed(() => mode.value === 'login' ? '重新回到书页之间' : '留一处安静给自己')
const description = computed(() => mode.value === 'login'
  ? '继续你的阅读，也继续那些没有读完的句子。'
  : '把书、进度与想法收在一处，随时回来。')

function selectMode(next: AuthMode): void {
  mode.value = next
}
</script>

<template>
  <main class="flex h-screen w-screen overflow-hidden bg-parchment-100">
    <section class="relative h-full w-[58%] overflow-hidden bg-[#181817]">
      <QuoteMarquee />
    </section>

    <section class="h-full w-[42%] overflow-y-auto border-l border-[#181817]/8 bg-[#F7F5F0] px-[clamp(4rem,6vw,7.5rem)]">
      <div class="flex min-h-full items-center py-14">
        <div class="w-full max-w-[430px]">
          <div>
            <p class="text-[10px] font-semibold uppercase tracking-[0.3em] text-clay-600">
              {{ mode === 'login' ? 'Welcome back' : 'Begin your library' }}
            </p>
            <h1 class="mt-4 font-serif text-[clamp(3.5rem,4.6vw,4.75rem)] font-medium leading-[0.92] tracking-[-0.055em] text-[#1D2A23]">
              {{ title }}
            </h1>
            <p class="mt-6 max-w-sm text-[14px] leading-7 text-ink-700">{{ description }}</p>
          </div>

          <div class="mt-11 grid grid-cols-2 border-b border-[#1D2A23]/15" role="tablist" aria-label="认证方式">
            <button
              v-for="option in [
                { value: 'login', label: '登录' },
                { value: 'register', label: '注册' },
              ] as const"
              :key="option.value"
              type="button"
              role="tab"
              :aria-selected="mode === option.value"
              class="focus-ring relative pb-3.5 text-left text-sm font-semibold text-[#7A847E] transition hover:text-[#1D2A23]"
              :class="mode === option.value ? '!text-[#1D2A23]' : ''"
              @click="selectMode(option.value)"
            >
              {{ option.label }}
              <span v-if="mode === option.value" class="absolute inset-x-0 -bottom-px h-0.5 bg-clay-600" />
            </button>
          </div>

          <form class="mt-9 space-y-7" @submit.prevent>
            <label class="block">
              <span class="text-[11px] font-semibold tracking-[0.06em] text-ink-700">用户名</span>
              <input
                v-model="form.username"
                name="username"
                autocomplete="username"
                maxlength="20"
                class="focus-ring mt-2 w-full border-0 border-b border-[#1D2A23]/25 bg-transparent px-0 py-3 text-[15px] text-[#1D2A23] outline-none transition placeholder:text-ink-500/65 focus:border-clay-600"
                placeholder="你的阅读名字"
              />
            </label>

            <label v-if="mode === 'register'" class="block">
              <span class="text-[11px] font-semibold tracking-[0.06em] text-ink-700">
                昵称 <em class="font-normal not-italic text-ink-500">可选</em>
              </span>
              <input
                v-model="form.nickname"
                name="nickname"
                autocomplete="nickname"
                maxlength="50"
                class="focus-ring mt-2 w-full border-0 border-b border-[#1D2A23]/25 bg-transparent px-0 py-3 text-[15px] text-[#1D2A23] outline-none transition placeholder:text-ink-500/65 focus:border-clay-600"
                placeholder="希望怎样被称呼"
              />
            </label>

            <label class="block">
              <span class="text-[11px] font-semibold tracking-[0.06em] text-ink-700">密码</span>
              <span class="relative mt-2 block">
                <input
                  v-model="form.password"
                  :type="showPassword ? 'text' : 'password'"
                  name="password"
                  :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
                  maxlength="32"
                  class="focus-ring w-full border-0 border-b border-[#1D2A23]/25 bg-transparent px-0 py-3 pr-10 text-[15px] text-[#1D2A23] outline-none transition placeholder:text-ink-500/65 focus:border-clay-600"
                  placeholder="至少 6 个字符"
                />
                <button
                  type="button"
                  class="focus-ring absolute right-0 top-1/2 grid size-8 -translate-y-1/2 place-items-center rounded-full text-ink-500 hover:bg-[#1D2A23]/5 hover:text-[#1D2A23]"
                  :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                  @click="showPassword = !showPassword"
                >
                  <EyeOff v-if="showPassword" :size="17" />
                  <Eye v-else :size="17" />
                </button>
              </span>
            </label>

            <div class="flex items-center justify-between pt-1">
              <label class="flex items-center gap-2.5 text-xs text-ink-700">
                <input type="checkbox" class="size-4 accent-[#1D2A23]" />
                保持登录
              </label>
              <span class="text-[11px] tracking-[0.05em] text-ink-500">安全连接</span>
            </div>

            <button
              type="submit"
              class="focus-ring group flex w-full items-center justify-between rounded-full bg-[#1D2A23] px-5 py-4 text-sm font-semibold text-[#F7F5F0] transition hover:bg-[#2A3B31]"
            >
              <span>{{ mode === 'login' ? '进入阅读空间' : '创建阅读空间' }}</span>
              <span class="grid size-8 place-items-center rounded-full bg-white/12 transition group-hover:translate-x-0.5">
                <ArrowRight :size="16" />
              </span>
            </button>
          </form>

          <p class="mt-8 text-[11px] leading-6 text-ink-500">
            {{ mode === 'login' ? '第一次来到这里？切换到注册，建立自己的书架。' : '已经有阅读空间？直接返回登录。' }}
          </p>
        </div>
      </div>
    </section>
  </main>
</template>
