<script setup lang="ts">
import { computed, ref } from 'vue'
import { PenLine } from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'

import { listBooks } from '@/features/book/book-api'
import AppShell from '@/shared/components/AppShell.vue'
import PageHeader from '@/shared/components/PageHeader.vue'

import ReflectionEditor from './ReflectionEditor.vue'
import ReflectionList from './ReflectionList.vue'

const grouping = ref<'time' | 'book'>('time')
const writing = ref(false)
const selectedBookId = ref<number | ''>('')
const queryClient = useQueryClient()

const booksQuery = useQuery({
  queryKey: ['reflection-book-picker'],
  queryFn: () => listBooks({ page: 1, size: 100 }),
})
const books = computed(() => booksQuery.data.value?.records ?? [])
const selectedBook = computed(() => books.value.find((book) => book.id === selectedBookId.value))

function startWriting(): void {
  if (!selectedBookId.value && books.value[0]) selectedBookId.value = books.value[0].id
  writing.value = true
}

async function onSaved(): Promise<void> {
  writing.value = false
  await queryClient.invalidateQueries({ queryKey: ['reflections'] })
}
</script>

<template>
  <AppShell active="reflections">
    <PageHeader eyebrow="AFTERTHOUGHTS" title="读后札记">每一章、每一本书读完后的自己</PageHeader>

    <section class="mt-5 flex flex-wrap items-center justify-between gap-4 border-b border-[#E5E2DC] pb-4" aria-label="札记视图">
      <div class="flex items-center gap-6 text-sm" role="group" aria-label="分组方式">
        <button
          v-for="option in [{ value: 'time', label: '按时间' }, { value: 'book', label: '按书' }] as const"
          :key="option.value"
          type="button"
          class="focus-ring relative pb-1"
          :class="grouping === option.value ? 'text-[#1A1918]' : 'text-[#8C8881] hover:text-[#1A1918]'"
          :aria-pressed="grouping === option.value"
          @click="grouping = option.value"
        >
          {{ option.label }}
          <span v-if="grouping === option.value" class="absolute inset-x-0 -bottom-[17px] h-px bg-[#1A1918]" aria-hidden="true" />
        </button>
      </div>
      <div class="flex items-center gap-3">
        <label class="sr-only" for="reflection-book">选择书籍</label>
        <select
          id="reflection-book"
          v-model="selectedBookId"
          class="focus-ring h-9 max-w-[200px] truncate rounded border border-[#E5E2DC] bg-transparent px-2 text-xs text-[#5F5C56]"
          :disabled="books.length === 0"
        >
          <option value="" disabled>选择一本书</option>
          <option v-for="book in books" :key="book.id" :value="book.id">{{ book.title }}</option>
        </select>
        <button
          type="button"
          class="focus-ring inline-flex h-9 items-center gap-2 rounded bg-[#1A1918] px-4 text-xs text-white disabled:opacity-50"
          :disabled="books.length === 0"
          @click="startWriting"
        >
          <PenLine :size="14" aria-hidden="true" />
          写全书札记
        </button>
      </div>
    </section>

    <ReflectionList class="mt-6" :grouping="grouping">
      <template #empty>
        <div>
          <p class="font-serif text-2xl">还没有写下札记</p>
          <p class="mt-3 text-sm text-[#7A7770]">读完一章或一本书时，阅读器会轻轻问你一句；也可以在这里直接写。</p>
        </div>
      </template>
    </ReflectionList>

    <ReflectionEditor
      v-if="writing && selectedBook"
      :book-id="selectedBook.id"
      :book-title="selectedBook.title"
      :spine-index="null"
      @close="writing = false"
      @saved="onSaved"
    />
  </AppShell>
</template>
