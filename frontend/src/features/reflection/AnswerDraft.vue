<script setup lang="ts">
import { computed, ref } from 'vue'
import { Feather } from 'lucide-vue-next'
import { useQueryClient } from '@tanstack/vue-query'
import type { ReadingSource } from '@/features/reader/readingBrief'
import { useDraft } from '@/shared/useDraft'
import ReflectionEditor from './ReflectionEditor.vue'
import { fromAnswer } from './reflectionApi'

const props = defineProps<{ bookId: number; requestId: string; content: string; sources: (ReadingSource & { bookTitle?: string | null })[] }>()
const cache = useQueryClient()
const open = ref(false)
const saved = ref<number>()
const local = computed(() => props.sources.filter(s => s.bookId === props.bookId && /^[CNR]\d+$/.test(s.label)))
const key = computed(() => 'answer.' + props.bookId + '.' + props.requestId)
const { text: saveId, clear } = useDraft(() => key.value + '.saveId')
async function submit(content: string) {
  if (!saveId.value) saveId.value = crypto.randomUUID()
  return (await fromAnswer(props.bookId, props.requestId, saveId.value, content)).id
}
function confirmed(id: number) {
  saved.value = id
  open.value = false
  clear()
  saveId.value = ''
  for (const name of ['reflections', 'materials', 'home']) void cache.invalidateQueries({ queryKey: [name] })
}
</script>

<template>
  <div v-if="local.length" class="mt-3 flex items-center gap-4 text-xs text-[#365f50]">
    <a v-if="saved" class="focus-ring underline" :href="'/books/' + bookId + '?tab=reflections&reflection=' + saved">查看已保存札记</a>
    <button type="button" class="focus-ring inline-flex items-center gap-1 hover:underline" @click="open = true">
      <Feather :size="14" />{{ saved ? '另建札记' : '整理成札记' }}
    </button>
    <ReflectionEditor v-if="open" :book-id="bookId" :book-title="local[0]?.bookTitle || '本书'"
      :draft="{ key, initial: content, submit }" @confirmed="confirmed" @close="open = false">
      <template #sources>
        <p v-for="s in local" :key="s.label" class="mt-1 border-l-2 pl-2">
          [{{ s.label }}] {{ s.label.startsWith('N') ? '划线与批注' : s.label.startsWith('R') ? '札记' : '原文' }} · {{ s.excerpt }}
        </p>
      </template>
    </ReflectionEditor>
  </div>
</template>
