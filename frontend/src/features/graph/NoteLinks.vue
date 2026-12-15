<script setup lang="ts">
import { computed } from 'vue'
import { ArrowUpRight, Waypoints } from 'lucide-vue-next'
import { useQuery } from '@tanstack/vue-query'

import { listNoteLinks, nodeLocation, RELATION_LABELS, type RelatedLink } from './graphApi'

const props = defineProps<{
  noteId: number
  /** The book being read: related notes in it jump in place instead of navigating. */
  bookId: number
}>()

const emit = defineEmits<{
  jump: [cfi: string]
}>()

const linksQuery = useQuery({
  queryKey: computed(() => ['note-links', props.noteId]),
  queryFn: () => listNoteLinks(props.noteId),
})
const links = computed(() => linksQuery.data.value ?? [])

function inPlace(link: RelatedLink): string | null {
  return link.other.type === 'NOTE' && link.other.bookId === props.bookId && link.other.cfi ? link.other.cfi : null
}
</script>

<template>
  <section v-if="links.length" class="mt-5 border-t border-[#EFECE6] pt-4" aria-label="关联笔记" data-testid="note-links">
    <h3 class="flex items-center gap-1.5 text-[11px] text-[#8C8881]">
      <Waypoints :size="12" aria-hidden="true" />与这段呼应的 {{ links.length }} 处
    </h3>
    <ul class="mt-2 max-h-48 space-y-2 overflow-y-auto">
      <li v-for="link in links" :key="link.linkId">
        <p v-if="!nodeLocation(link.other)" class="text-xs text-[#625E57]">关联来源暂无可用位置</p>
        <component
          v-else
          :is="inPlace(link) ? 'button' : 'RouterLink'"
          v-bind="inPlace(link) ? { type: 'button' } : { to: nodeLocation(link.other) ?? '' }"
          class="focus-ring block w-full rounded border border-[#EFECE6] p-2.5 text-left hover:border-[#D8D4CC]"
          @click="inPlace(link) && emit('jump', inPlace(link)!)"
        >
          <span class="flex items-center gap-1 text-[10px] text-[#8C8881]">
            {{ RELATION_LABELS[link.relationType] }} · {{ link.other.bookId === bookId ? '本书' : link.other.bookTitle }}
            <ArrowUpRight v-if="!inPlace(link)" :size="10" aria-hidden="true" />
          </span>
          <span class="mt-0.5 block font-serif text-xs leading-5 text-[#3F3D39]">{{ link.other.label }}</span>
          <span v-if="link.other.chapterTitle" class="block text-xs">{{ link.other.chapterTitle }}{{ link.other.type === 'PASSAGE' ? ' · 章级定位' : '' }}</span>
          <span class="mt-1 block text-[11px] leading-5 text-[#7A7770]">{{ link.explanation }}</span>
        </component>
      </li>
    </ul>
  </section>
</template>
