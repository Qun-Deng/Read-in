<script setup lang="ts">
import { formatNoteDate } from '@/features/note/formatDate'

import { reflectionScope, type Reflection } from './reflectionApi'

withDefaults(defineProps<{
  reflection: Reflection
  showBook?: boolean
}>(), {
  showBook: true,
})
</script>

<template>
  <article class="rounded border border-[#E5E2DC] bg-[#FCFBF9] p-5">
    <div class="flex flex-wrap items-baseline gap-x-2 gap-y-1 text-[11px] text-[#8C8881]">
      <RouterLink
        v-if="showBook"
        :to="{ name: 'book', params: { bookId: reflection.bookId }, query: { tab: 'reflections' } }"
        class="focus-ring text-[#5F5C56] hover:text-[#1A1918] hover:underline"
      >
        《{{ reflection.bookTitle }}》
      </RouterLink>
      <span class="tracking-[0.08em]">{{ reflectionScope(reflection) }}</span>
    </div>
    <p class="mt-3 whitespace-pre-line font-serif text-[15px] leading-[1.85] text-[#2C2A28]">{{ reflection.content }}</p>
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
