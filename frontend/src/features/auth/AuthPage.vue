<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ArrowRight, Eye, EyeOff } from 'lucide-vue-next'

import BrandMark from '@/shared/components/BrandMark.vue'

import readingRoom from '@/assets/reading-room.jpg'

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
  <main class="min-h-screen bg-parchment-100 lg:grid lg:grid-cols-[minmax(0,1.18fr)_minmax(460px,0.82fr)]">
    <section class="relative min-h-[27vh] overflow-hidden lg:min-h-screen">
      <img
        :src="readingRoom"
        alt="窗边木桌上摊开的书、眼镜与茶杯"
        class="auth-image absolute inset-0 h-full w-full object-cover"
        fetchpriority="high"
      />
      <div class="absolute inset-0 bg-[linear-gradient(180deg,rgba(8,24,18,0.22)_0%,rgba(8,24,18,0.05)_34%,rgba(8,24,18,0.72)_100%)]" />

      <div class="relative z-10 flex h-full min-h-[27vh] flex-col justify-between p-5 sm:p-8 lg:min-h-screen lg:p-10">
        <BrandMark light />

        <div class="max-w-[560px] pb-1 lg:pb-5">
          <p class="text-[10px] font-semibold uppercase tracking-[0.28em] text-white/65">A private reading room</p>
          <p class="mt-2 max-w-md font-serif text-[22px] font-medium leading-[1.35] tracking-[-0.02em] text-white sm:mt-3 sm:text-[32px]">
            书页之间，留一点只属于自己的时间。
          </p>
        </div>
      </div>
    </section>

    <section class="flex min-h-[73vh] items-center bg-parchment-100 px-6 py-10 sm:px-10 sm:py-12 lg:min-h-screen lg:border-l lg:border-forest-950/8 lg:px-[clamp(3rem,6vw,7rem)] lg:py-16">
      <div class="mx-auto w-full max-w-[430px] lg:mx-0">
        <div>
          <p class="text-[10px] font-semibold uppercase tracking-[0.28em] text-clay-600">
            {{ mode === 'login' ? 'Welcome back' : 'Begin your library' }}
          </p>
          <h1 class="mt-3 font-serif text-[clamp(2.5rem,5vw,4rem)] font-medium leading-[0.98] tracking-[-0.045em] text-forest-950">
            {{ title }}
          </h1>
          <p class="mt-5 max-w-sm text-sm leading-7 text-ink-700">{{ description }}</p>
        </div>

        <div class="mt-10 grid grid-cols-2 border-b border-forest-950/15" role="tablist" aria-label="认证方式">
          <button
            v-for="option in [
              { value: 'login', label: '登录' },
              { value: 'register', label: '注册' },
            ] as const"
            :key="option.value"
            type="button"
            role="tab"
            :aria-selected="mode === option.value"
            class="focus-ring relative pb-3 text-left text-sm font-semibold text-ink-500 transition hover:text-forest-950"
            :class="mode === option.value ? '!text-forest-950' : ''"
            @click="selectMode(option.value)"
          >
            {{ option.label }}
            <span
              v-if="mode === option.value"
              class="absolute inset-x-0 -bottom-px h-0.5 bg-clay-600"
            />
          </button>
        </div>

        <form class="mt-8 space-y-6" @submit.prevent>
          <label class="block">
            <span class="text-[11px] font-semibold tracking-[0.05em] text-ink-700">用户名</span>
            <input
              v-model="form.username"
              name="username"
              autocomplete="username"
              maxlength="20"
              class="focus-ring mt-2 w-full border-0 border-b border-forest-950/25 bg-transparent px-0 py-2.5 text-[15px] text-forest-950 outline-none transition placeholder:text-ink-500/70 focus:border-clay-600"
              placeholder="你的阅读名字"
            />
          </label>

          <label v-if="mode === 'register'" class="block">
            <span class="text-[11px] font-semibold tracking-[0.05em] text-ink-700">昵称 <em class="font-normal not-italic text-ink-500">可选</em></span>
            <input
              v-model="form.nickname"
              name="nickname"
              autocomplete="nickname"
              maxlength="50"
              class="focus-ring mt-2 w-full border-0 border-b border-forest-950/25 bg-transparent px-0 py-2.5 text-[15px] text-forest-950 outline-none transition placeholder:text-ink-500/70 focus:border-clay-600"
              placeholder="希望怎样被称呼"
            />
          </label>

          <label class="block">
            <span class="text-[11px] font-semibold tracking-[0.05em] text-ink-700">密码</span>
            <span class="relative mt-2 block">
              <input
                v-model="form.password"
                :type="showPassword ? 'text' : 'password'"
                name="password"
                :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
                maxlength="32"
                class="focus-ring w-full border-0 border-b border-forest-950/25 bg-transparent px-0 py-2.5 pr-10 text-[15px] text-forest-950 outline-none transition placeholder:text-ink-500/70 focus:border-clay-600"
                placeholder="至少 6 个字符"
              />
              <button
                type="button"
                class="focus-ring absolute right-0 top-1/2 grid size-8 -translate-y-1/2 place-items-center rounded-full text-ink-500 hover:bg-forest-950/5 hover:text-forest-950"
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
              <input type="checkbox" class="size-4 accent-forest-950" />
              保持登录
            </label>
            <span class="text-[11px] text-ink-500">安全连接</span>
          </div>

          <button
            type="submit"
            class="focus-ring group flex w-full items-center justify-between rounded-full bg-forest-950 px-5 py-4 text-sm font-semibold text-parchment-50 transition hover:bg-forest-900"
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
    </section>
  </main>
</template>
