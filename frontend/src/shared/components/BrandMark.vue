<script setup lang="ts">
import { BookOpen } from 'lucide-vue-next'

withDefaults(
  defineProps<{
    compact?: boolean
  }>(),
  {
    compact: false,
  },
)
</script>

<template>
  <div class="inline-flex items-center gap-3">
    <span
      class="grid size-10 place-items-center rounded-xl bg-ink-950 text-paper-50 shadow-[0_8px_20px_rgba(24,34,29,0.16)]"
    >
      <BookOpen :size="20" :stroke-width="1.8" />
    </span>
    <span v-if="!compact" class="leading-none">
      <strong class="block text-[17px] tracking-[0.02em] text-ink-950">Read-in</strong>
      <small class="mt-1 block text-[10px] uppercase tracking-[0.22em] text-ink-600">Reading desk</small>
    </span>
  </div>
</template>
