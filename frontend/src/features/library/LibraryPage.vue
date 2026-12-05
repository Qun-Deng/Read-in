<script setup lang="ts">
import { BookPlus, Search, SlidersHorizontal } from 'lucide-vue-next'

import { useAuthStore } from '@/features/auth/auth-store'

const auth = useAuthStore()
</script>

<template>
  <main class="mx-auto min-h-screen w-full max-w-[1480px] px-5 py-7 sm:px-8 md:px-10 lg:px-12 lg:py-10">
    <header class="flex flex-col gap-6 border-b border-ink-950/8 pb-7 sm:flex-row sm:items-end sm:justify-between">
      <div>
        <p class="text-xs font-semibold uppercase tracking-[0.18em] text-sage-600">My library</p>
        <h1 class="mt-2 text-3xl font-semibold tracking-[-0.035em] text-ink-950">
          {{ auth.displayName }}，今天读点什么
        </h1>
      </div>
      <button
        type="button"
        disabled
        class="focus-ring inline-flex items-center justify-center gap-2 rounded-xl bg-ink-950 px-4 py-3 text-sm font-semibold text-paper-50 opacity-60"
      >
        <BookPlus :size="18" />
        上传 EPUB
      </button>
    </header>

    <section class="mt-7 flex flex-col gap-3 lg:flex-row lg:items-center lg:justify-between">
      <label class="relative block max-w-xl flex-1">
        <span class="sr-only">搜索书名</span>
        <Search class="pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2 text-ink-400" :size="18" />
        <input
          type="search"
          disabled
          class="w-full rounded-xl border border-ink-950/10 bg-paper-50 py-3 pl-11 pr-4 text-sm text-ink-950"
          placeholder="搜索书名"
        />
      </label>
      <div class="flex items-center gap-2">
        <span
          class="inline-flex items-center gap-2 rounded-lg border border-ink-950/10 bg-paper-50 px-3 py-2 text-xs font-semibold text-ink-600"
        >
          <SlidersHorizontal :size="15" />
          全部
        </span>
      </div>
    </section>

    <section
      class="mt-8 grid min-h-[390px] place-items-center rounded-2xl border border-dashed border-ink-950/15 bg-paper-50/55 px-6 text-center"
    >
      <div class="max-w-md">
        <span class="mx-auto grid size-16 place-items-center rounded-2xl bg-sage-100 text-sage-600">
          <BookPlus :size="27" :stroke-width="1.7" />
        </span>
        <h2 class="mt-5 text-xl font-semibold tracking-[-0.02em] text-ink-950">书架还是空的</h2>
        <p class="mt-2 text-sm leading-6 text-ink-600">拖入一本 EPUB，建立你的个人书房。</p>
        <button
          type="button"
          disabled
          class="mt-6 rounded-xl bg-ink-950 px-4 py-3 text-sm font-semibold text-paper-50 opacity-55"
        >
          选择文件
        </button>
      </div>
    </section>
  </main>
</template>
