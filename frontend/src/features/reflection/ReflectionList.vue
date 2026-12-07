<script setup lang="ts">
import { computed, ref } from 'vue'
import { LoaderCircle, Pencil, Trash2 } from 'lucide-vue-next'
import { useInfiniteQuery, useQueryClient } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'

import ReflectionCard from './ReflectionCard.vue'
import ReflectionEditor from './ReflectionEditor.vue'
import { deleteReflection, listReflections, type Reflection } from './reflectionApi'

const PAGE_SIZE = 20

const props = withDefaults(defineProps<{
  /** Limit to one book (book detail page); omit for every book. */
  bookId?: number
  grouping?: 'time' | 'book'
}>(), {
  bookId: undefined,
  grouping: 'time',
})

const queryClient = useQueryClient()
const query = useInfiniteQuery({
  queryKey: computed(() => ['reflections', props.bookId ?? 'all']),
  queryFn: ({ pageParam }) => listReflections({ bookId: props.bookId, page: pageParam, size: PAGE_SIZE }),
  initialPageParam: 1,
  getNextPageParam: (last) => (last.page < last.pages ? last.page + 1 : undefined),
})

const reflections = computed(() => query.data.value?.pages.flatMap((page) => page.records) ?? [])
const total = computed(() => query.data.value?.pages[0]?.total ?? 0)
const groups = computed(() => {
  if (props.grouping === 'time') return [{ key: 'all', title: '', items: reflections.value }]
  const byBook = new Map<number, { key: string; title: string; items: Reflection[] }>()
  for (const reflection of reflections.value) {
    const group = byBook.get(reflection.bookId) ?? { key: `book-${reflection.bookId}`, title: reflection.bookTitle, items: [] }
    group.items.push(reflection)
    byBook.set(reflection.bookId, group)
  }
  return [...byBook.values()]
})

const editing = ref<Reflection | null>(null)
const deleteTarget = ref<Reflection | null>(null)
const deleting = ref(false)
const deleteError = ref('')

async function refresh(): Promise<void> {
  await queryClient.invalidateQueries({ queryKey: ['reflections'] })
}

async function onSaved(): Promise<void> {
  editing.value = null
  await refresh()
}

async function confirmDelete(): Promise<void> {
  if (!deleteTarget.value) return
  deleting.value = true
  deleteError.value = ''
  try {
    await deleteReflection(deleteTarget.value.id)
    deleteTarget.value = null
    await refresh()
  } catch (error) {
    deleteError.value = error instanceof ApiError ? error.message : '删除失败，请稍后重试'
  } finally {
    deleting.value = false
  }
}

defineExpose({ total })
</script>

<template>
  <div>
    <div v-if="query.isPending.value" class="grid min-h-[240px] place-items-center" role="status">
      <LoaderCircle class="animate-spin text-[#7A7770]" :size="20" aria-label="正在加载札记" />
    </div>
    <div v-else-if="query.isError.value" class="grid min-h-[240px] place-items-center text-center" role="alert">
      <div>
        <p class="text-sm text-[#7A7770]">札记暂时无法加载</p>
        <button type="button" class="focus-ring mt-4 text-sm underline underline-offset-4" @click="query.refetch()">重新加载</button>
      </div>
    </div>
    <div v-else-if="reflections.length === 0" class="grid min-h-[240px] place-items-center text-center" role="status">
      <slot name="empty">
        <p class="font-serif text-xl">还没有写下札记</p>
      </slot>
    </div>

    <template v-else>
      <section v-for="group in groups" :key="group.key" class="mt-6 first:mt-0" :aria-label="group.title || undefined">
        <h3 v-if="group.title" class="mb-3 flex items-center gap-3 text-xs tracking-[0.12em] text-[#7A7770]">
          《{{ group.title }}》
          <span class="h-px flex-1 bg-[#E5E2DC]" aria-hidden="true" />
          <span class="text-[10px] text-[#9A968F]">{{ group.items.length }}</span>
        </h3>
        <div class="grid gap-4 lg:grid-cols-2">
          <ReflectionCard v-for="reflection in group.items" :key="reflection.id" :reflection="reflection" :show-book="!bookId && grouping === 'time'">
            <template #actions>
              <button type="button" class="focus-ring grid size-7 place-items-center text-[#9A968F] hover:text-[#1A1918]" :aria-label="`修改札记 ${reflection.id}`" @click="editing = reflection">
                <Pencil :size="13" aria-hidden="true" />
              </button>
              <button type="button" class="focus-ring grid size-7 place-items-center text-[#9A968F] hover:text-[#8B4940]" :aria-label="`删除札记 ${reflection.id}`" @click="deleteTarget = reflection">
                <Trash2 :size="14" aria-hidden="true" />
              </button>
            </template>
          </ReflectionCard>
        </div>
      </section>
      <p class="sr-only" role="status">共 {{ total }} 篇札记</p>
      <div v-if="query.hasNextPage.value" class="mt-8 text-center">
        <button type="button" class="focus-ring text-sm text-[#5F5C56] underline underline-offset-4" :disabled="query.isFetchingNextPage.value" @click="query.fetchNextPage()">
          {{ query.isFetchingNextPage.value ? '正在加载…' : '加载更多' }}
        </button>
      </div>
    </template>

    <ReflectionEditor
      v-if="editing"
      :book-title="editing.bookTitle"
      :reflection="editing"
      @close="editing = null"
      @saved="onSaved"
    />
    <ConfirmModal
      :open="Boolean(deleteTarget)"
      title="删除这篇札记？"
      :description="deleteTarget ? `“${deleteTarget.content.slice(0, 40)}”删除后无法恢复。` : ''"
      confirm-label="删除"
      :busy="deleting"
      :error="deleteError"
      @cancel="deleteTarget = null"
      @confirm="confirmDelete"
    />
  </div>
</template>
