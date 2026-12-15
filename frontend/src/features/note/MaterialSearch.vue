<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { ChevronLeft, ChevronRight, Pencil, Search, Star } from 'lucide-vue-next'
import { apiRequest } from '@/shared/api/http'
import type { PageResult } from '@/shared/types/api'
import ReflectionCard from '@/features/reflection/ReflectionCard.vue'
import ReflectionEditor from '@/features/reflection/ReflectionEditor.vue'
import type { Reflection } from '@/features/reflection/reflectionApi'
import { HIGHLIGHT_OPTIONS } from './highlightOptions'
import { updateNote, type BookNote } from './noteApi'
import NoteCard from './NoteCard.vue'

interface Entry { note?: BookNote; reflection?: Reflection; favorite: boolean }
interface Matches { results: PageResult<Entry>; chapters: string[]; emptyBook: boolean }
const props = defineProps<{ bookId: number }>()
const client = useQueryClient()
const keyword = ref('')
const q = ref('')
const kind = ref('ALL')
const color = ref('')
const chapter = ref('')
const favorites = ref(false)
const page = ref(1)
const url = '/books/' + props.bookId + '/materials'
const filters = computed(() => ({
  q: q.value, kind: kind.value, color: color.value, chapter: chapter.value, favorites: favorites.value,
}))
watch(filters, () => { page.value = 1 }, { flush: 'sync' })
watch(keyword, (value, _, onCleanup) => {
  const timer = setTimeout(() => { q.value = value.trim() }, 250)
  onCleanup(() => clearTimeout(timer))
})
const { data, isError, refetch } = useQuery({
  queryKey: computed(() => ['materials', props.bookId, filters.value, page.value]),
  queryFn: () => apiRequest<Matches>({ method: 'GET', url, params: { ...filters.value, page: page.value } }),
  retry: false,
  staleTime: 0,
})
const chapters = ref<string[]>([])
watch(data, (value) => {
  if (!value) return
  chapters.value = value.chapters
  page.value = Math.min(page.value, Math.max(1, value.results.pages))
}, { immediate: true })

function clear() {
  keyword.value = q.value = color.value = chapter.value = ''
  kind.value = 'ALL'
  favorites.value = false
  page.value = 1
}

const busy = ref(false)
const error = ref('')
const editing = ref<Reflection>()
const note = ref<BookNote>()
const content = ref('')
async function refresh() {
  editing.value = undefined
  note.value = undefined
  await Promise.all(['materials', 'reflections', 'book-notes'].map(key => client.invalidateQueries({ queryKey: [key] })))
}
async function change(entry?: Entry) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    if (entry) {
      const path = entry.note ? '/NOTE/' + entry.note.id : '/REFLECTION/' + entry.reflection!.id
      await apiRequest({ method: 'PUT', url: url + path + '/favorite', params: { value: !entry.favorite } })
      await refetch()
    } else if (note.value) {
      await updateNote(note.value.id, { color: note.value.color, noteContent: content.value.trim() || null })
      await refresh()
    }
  } catch {
    error.value = '修改失败，请重试'
  } finally {
    busy.value = false
  }
}
function edit(entry: Entry) {
  error.value = ''
  editing.value = entry.reflection
  note.value = entry.note
  content.value = entry.note?.noteContent ?? ''
}
</script>

<template>
  <section class="mt-6 text-sm" aria-label="查找资料">
    <div class="flex flex-wrap items-center gap-3 text-[#514F49]">
      <label class="flex h-10 min-w-48 flex-1 items-center gap-2 rounded border border-[#D8D4CC] bg-white px-3 focus-within:border-black">
        <Search :size="16" />
        <input v-model="keyword" aria-label="搜索本书资料" placeholder="搜索原文、批注和札记" class="w-full outline-none" maxlength="255" type="search" />
      </label>
      <select v-model="kind" aria-label="资料类型" class="focus-ring h-10" @change="color = ''">
        <option value="ALL">全部类型</option><option value="NOTE">划线</option>
        <option value="ANNOTATION">有批注</option><option value="REFLECTION">札记</option>
      </select>
      <select v-model="chapter" aria-label="章节" class="focus-ring h-10 max-w-44">
        <option value="">全部章节</option>
        <option v-for="name in chapters" :key="name">{{ name }}</option>
      </select>
      <div v-if="kind !== 'REFLECTION'" class="flex gap-2">
        <button v-for="opt in HIGHLIGHT_OPTIONS" :key="opt.value" class="focus-ring size-5 rounded-full"
          :style="{ backgroundColor: opt.swatch }" :class="{ 'ring-1 ring-black ring-offset-2': color === opt.value }"
          :title="'划线：' + opt.label" :aria-label="opt.label" :aria-pressed="color === opt.value"
          @click="color = color === opt.value ? '' : opt.value" />
      </div>
      <label class="flex items-center gap-1"><input v-model="favorites" type="checkbox" />只看收藏</label>
      <button class="focus-ring underline underline-offset-4" @click="clear">清空筛选</button>
    </div>
    <p v-if="error && !note" role="alert" class="mt-4 text-red-800">{{ error }}</p>
    <p v-if="isError" class="my-16 text-center" role="alert">资料加载失败 <button class="underline" @click="refetch()">重试</button></p>
    <p v-else-if="!data" role="status" class="my-16 text-center">正在查找…</p>
    <p v-else-if="!data.results.total" role="status" class="my-16 text-center">{{ data.emptyBook ? '这本书还没有划线或札记' : '没有符合条件的资料' }}</p>
    <template v-else>
      <div class="my-5 flex items-center justify-end gap-3 text-xs">
        <span role="status">共 {{ data.results.total }} 条</span>
        <button aria-label="上一页" :disabled="page === 1" class="disabled:opacity-30" @click="page--"><ChevronLeft :size="16" /></button>
        {{ page }} / {{ data.results.pages }}
        <button aria-label="下一页" :disabled="page >= data.results.pages" class="disabled:opacity-30" @click="page++"><ChevronRight :size="16" /></button>
      </div>
      <div class="grid grid-cols-2 items-start gap-4">
        <component v-for="item in data.results.records" :is="item.note ? NoteCard : ReflectionCard"
          :key="item.note ? 'n' + item.note.id : 'r' + item.reflection?.id" v-bind="item.note ? { note: item.note } : { reflection: item.reflection! }">
          <template #actions>
            <button class="focus-ring p-1" title="编辑" aria-label="编辑" @click="edit(item)"><Pencil :size="14" /></button>
            <button class="focus-ring p-1" :disabled="busy" :aria-pressed="item.favorite" :title="item.favorite ? '取消收藏' : '收藏'" @click="change(item)">
              <Star :size="16" :fill="item.favorite ? '#E8BE4A' : 'none'" />
            </button>
          </template>
        </component>
      </div>
    </template>
    <ReflectionEditor v-if="editing" :reflection="editing" :book-title="editing.bookTitle" @saved="refresh" @close="editing = undefined" />
    <div v-if="note" class="fixed inset-0 z-50 grid place-items-center bg-black/25">
      <form role="dialog" aria-label="编辑批注" class="w-[480px] rounded bg-white p-6" @submit.prevent="change()">
        <blockquote class="max-h-40 overflow-auto whitespace-pre-wrap font-serif">{{ note.quoteText }}</blockquote>
        <textarea v-model="content" :disabled="busy" aria-label="批注" maxlength="10000" rows="6" class="focus-ring my-4 w-full rounded border p-3" />
        <p v-if="error" role="alert">{{ error }}</p>
        <div class="flex justify-end gap-4">
          <button type="button" :disabled="busy" @click="note = undefined; error = ''">取消</button>
          <button class="rounded bg-[#1A1918] px-4 py-2 text-white" :disabled="busy">保存批注</button>
        </div>
      </form>
    </div>
  </section>
</template>
