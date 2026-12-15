<script setup lang="ts">
import { formatNoteDate } from '@/features/note/formatDate'
import ReflectionSources from './ReflectionSources.vue'

import { reflectionScope, type Reflection } from './reflectionApi'

defineProps<{
  reflection: Reflection
}>()
</script>

<template>
  <article class="rounded border border-[#E5E2DC] bg-[#FCFBF9] p-5">
    <div class="flex flex-wrap items-baseline gap-x-2 gap-y-1 text-[11px] text-[#8C8881]">
      <span class="tracking-[0.08em]">{{ reflectionScope(reflection) }}</span>
    </div>
    <p class="mt-3 whitespace-pre-line break-words font-serif text-[15px] leading-[1.85] text-[#2C2A28]">{{ reflection.content }}</p>
    <ReflectionSources :key="reflection.id" :id="reflection.id" />
    <div class="mt-4 flex items-center justify-between gap-4 border-t border-[#E5E2DC] pt-3">
      <time class="text-[11px] text-[#9A968F]" :datetime="reflection.createdAt">
        {{ formatNoteDate(reflection.createdAt) }}<template v-if="reflection.updatedAt !== reflection.createdAt"> · 已修改</template>
      </time>
      <div class="-mr-1.5 flex items-center gap-1">
        <slot name="actions" />
      </div>
    </div>
  </article>
</template>
