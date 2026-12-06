<script setup lang="ts">
import { BookOpenText } from 'lucide-vue-next'

withDefaults(
  defineProps<{
    light?: boolean
  }>(),
  {
    light: false,
  },
)
</script>

<template>
  <div class="inline-flex items-center gap-3">
    <span
      class="grid size-10 place-items-center rounded-full border"
      :class="light ? 'border-white/35 bg-white/10 text-white backdrop-blur-sm' : 'border-forest-950/15 text-forest-950'"
    >
      <BookOpenText :size="18" :stroke-width="1.7" />
    </span>
    <span
      class="font-serif text-[23px] font-semibold italic tracking-[-0.02em]"
      :class="light ? 'text-white' : 'text-forest-950'"
    >
      Read<span class="not-italic text-clay-600">/</span>In
    </span>
  </div>
</template>
