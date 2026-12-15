<script setup lang="ts">
import { computed, ref } from 'vue'
import { LoaderCircle, Pencil, Trash2 } from 'lucide-vue-next'
import { useInfiniteQuery, useQueryClient } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import { apiRequest } from '@/shared/api/http'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'

import ReflectionCard from './ReflectionCard.vue'
import ReflectionEditor from './ReflectionEditor.vue'
import { deleteReflection, listReflections, type Reflection } from './reflectionApi'

const PAGE_SIZE = 20

const props = defineProps<{ bookId: number; target?: number }>()
const emit = defineEmits<{ deleted: [] }>()

const queryClient = useQueryClient()
const query = useInfiniteQuery({
  queryKey: computed(() => ['reflections', props.bookId, props.target]),
  queryFn: async ({ pageParam }) => {
    if (!props.target) return listReflections({ bookId: props.bookId, page: pageParam, size: PAGE_SIZE })
    const record = await apiRequest<Reflection>({ method: 'GET', url: '/books/' + props.bookId + '/reflections/' + props.target })
    return { records: [record], total: 1, page: 1, pages: 1, size: 1 }
  },
  initialPageParam: 1,
  getNextPageParam: (last) => (last.page < last.pages ? last.page + 1 : undefined),
})

const reflections = computed(() => query.data.value?.pages.flatMap((page) => page.records) ?? [])
const total = computed(() => query.data.value?.pages[0]?.total ?? 0)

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
    if (props.target) emit('deleted')
    await refresh()
  } catch (error) {
    deleteError.value = error instanceof ApiError ? error.userMessage : '删除失败，请稍后重试'
  } finally {
    deleting.value = false
  }
}

</script>

<template>
  <div>
    <div v-if="query.isPending.value" class="grid min-h-[240px] place-items-center" role="status">
      <LoaderCircle class="animate-spin text-[#7A7770]" :size="20" aria-label="正在加载札记" />
    </div>
    <div v-else-if="query.isError.value" class="grid min-h-[240px] place-items-center text-center" role="alert">
      <div>
        <p class="text-sm text-[#7A7770]">{{ target ? '指定札记已删除或暂时无法加载' : '札记暂时无法加载' }}</p>
        <button type="button" class="focus-ring mt-4 text-sm underline underline-offset-4" @click="query.refetch()">重新加载</button>
      </div>
    </div>
    <div v-else-if="reflections.length === 0" class="grid min-h-[240px] place-items-center text-center" role="status">
      <slot name="empty">
        <p class="font-serif text-xl">还没有写下札记</p>
      </slot>
    </div>

    <template v-else>
      <div class="grid gap-4 grid-cols-2">
        <ReflectionCard v-for="reflection in reflections" :key="reflection.id" :reflection="reflection">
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
