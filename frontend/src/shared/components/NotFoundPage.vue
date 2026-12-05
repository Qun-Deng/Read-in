<script setup lang="ts">
import { RouterLink } from 'vue-router'
</script>

<template>
  <main class="grid min-h-screen place-items-center bg-paper-100 px-6">
    <section class="max-w-md text-center">
      <p class="text-xs font-semibold tracking-[0.2em] text-accent-600">404</p>
      <h1 class="mt-4 text-3xl font-semibold tracking-[-0.02em] text-ink-950">这条阅读路径不存在</h1>
      <p class="mt-3 text-sm leading-6 text-ink-600">检查地址，或回到书架继续阅读。</p>
      <RouterLink
        to="/"
        class="focus-ring mt-7 inline-flex items-center rounded-lg bg-ink-950 px-4 py-2.5 text-sm font-semibold text-paper-50"
      >
        返回书架
      </RouterLink>
    </section>
  </main>
</template>
