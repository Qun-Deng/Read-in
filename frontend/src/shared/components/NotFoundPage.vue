<script setup lang="ts">
import { ArrowLeft } from 'lucide-vue-next'
</script>

<template>
  <main class="grid min-h-screen place-items-center">
    <section class="text-center">
      <p class="font-serif text-6xl text-[#5F7F6A]">404</p>
      <h1 class="mt-5 font-serif text-2xl">找不到这个页面</h1>
      <p class="mt-3 text-sm text-[#706D67]">地址可能有误，或页面已移至别处。</p>
      <RouterLink to="/" class="focus-ring mt-6 inline-flex items-center gap-2 text-sm underline">
        <ArrowLeft :size="16" />返回首页
      </RouterLink>
    </section>
  </main>
</template>
