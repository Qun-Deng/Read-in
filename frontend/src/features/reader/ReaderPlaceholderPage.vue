<script setup lang="ts">
import { computed } from 'vue'
import { ArrowLeft } from 'lucide-vue-next'
import { useRoute } from 'vue-router'

const route = useRoute()
const bookId = computed(() => String(route.params.bookId))
</script>

<template>
  <main class="grid min-h-screen place-items-center bg-[#FCFBF9] px-12 text-[#1A1918]">
    <section class="w-full max-w-xl">
      <RouterLink to="/" class="focus-ring inline-flex items-center gap-2 text-xs text-[#7A7770] hover:text-[#1A1918]">
        <ArrowLeft :size="15" aria-hidden="true" />
        返回书架
      </RouterLink>
      <p class="mt-16 text-[10px] tracking-[0.2em] text-[#8C8881]">READING WORKSPACE</p>
      <h1 class="mt-4 font-serif text-[46px] leading-none">阅读器</h1>
      <p class="mt-5 text-sm text-[#7A7770]">书籍编号 {{ bookId }}</p>
    </section>
  </main>
</template>
