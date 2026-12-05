<script setup lang="ts">
import { RouterView } from 'vue-router'

import BrandMark from '@/shared/components/BrandMark.vue'
</script>

<template>
  <main class="relative grid min-h-screen overflow-hidden bg-paper-100 px-5 py-8 sm:px-8">
    <div
      class="pointer-events-none absolute inset-y-0 right-0 hidden w-[43%] border-l border-ink-950/8 bg-paper-50/70 lg:block"
      aria-hidden="true"
    >
      <div class="absolute inset-x-16 top-1/2 -translate-y-1/2">
        <div class="space-y-5 opacity-70">
          <div v-for="width in ['w-10/12', 'w-full', 'w-8/12', 'w-11/12', 'w-9/12']" :key="width">
            <div class="h-px bg-ink-950/12" />
            <div class="mt-4 h-2 rounded-full bg-ink-950/8" :class="width" />
            <div class="mt-2 h-2 w-7/12 rounded-full bg-ink-950/5" />
          </div>
        </div>
      </div>
    </div>

    <div class="relative z-10 flex w-full flex-col">
      <BrandMark />
      <div class="grid flex-1 place-items-center py-10 lg:justify-start lg:pl-[9vw]">
        <RouterView />
      </div>
      <p class="text-xs tracking-[0.08em] text-ink-400">Private reading workspace</p>
    </div>
  </main>
</template>
