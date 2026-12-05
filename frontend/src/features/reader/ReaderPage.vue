<script setup lang="ts">
import { ArrowLeft, BookOpen } from 'lucide-vue-next'
import { RouterLink, useRoute } from 'vue-router'

const route = useRoute()
</script>

<template>
  <main class="grid min-h-screen place-items-center bg-[#f7f3e9] px-6 text-ink-950">
    <div class="max-w-lg text-center">
      <span class="mx-auto grid size-16 place-items-center rounded-2xl bg-sage-100 text-sage-600">
        <BookOpen :size="28" :stroke-width="1.7" />
      </span>
      <p class="mt-5 text-xs font-semibold uppercase tracking-[0.18em] text-sage-600">Reader</p>
      <h1 class="mt-2 text-3xl font-semibold tracking-[-0.03em]">正在准备阅读器</h1>
      <p class="mt-3 text-sm leading-6 text-ink-600">书籍 {{ route.params.bookId }} 已进入阅读工作台。</p>
      <RouterLink to="/" class="focus-ring mt-6 inline-flex items-center gap-2 rounded-lg bg-ink-950 px-4 py-2.5 text-sm font-semibold text-paper-50">
        <ArrowLeft :size="16" />
        返回书架
      </RouterLink>
    </div>
  </main>
</template>
