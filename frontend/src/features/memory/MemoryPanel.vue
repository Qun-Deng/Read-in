<script setup lang="ts">
import { ref } from 'vue'
import { Brain, LoaderCircle, Trash2 } from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'

import { forgetMemory, listMemories, MEMORY_TYPE_LABELS, type ReaderMemory } from './memoryApi'

const queryClient = useQueryClient()
const forgettingId = ref<number | null>(null)
const errorMessage = ref('')

const memoriesQuery = useQuery({
  queryKey: ['reader-memories'],
  queryFn: listMemories,
})

function formatSalience(value: number): string {
  const pct = Math.round(Math.min(1, Math.max(0, Number(value) || 0)) * 100)
  return `重要度 ${pct}%`
}

function formatDate(iso: string): string {
  if (!iso) return ''
  const parsed = new Date(iso)
  if (Number.isNaN(parsed.getTime())) return ''
  return parsed.toLocaleDateString('zh-CN', { month: 'short', day: 'numeric' })
}

async function handleForget(memory: ReaderMemory): Promise<void> {
  if (forgettingId.value !== null) return
  forgettingId.value = memory.id
  errorMessage.value = ''
  try {
    await forgetMemory(memory.id)
    await queryClient.invalidateQueries({ queryKey: ['reader-memories'] })
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.message : '遗忘操作失败，请稍后重试'
  } finally {
    forgettingId.value = null
  }
}
</script>

<template>
  <div class="mt-5" data-testid="memory-panel">
    <p v-if="errorMessage" role="alert" class="mb-3 text-xs text-[#8B4940]">{{ errorMessage }}</p>

    <div v-if="memoriesQuery.isPending.value" class="flex items-center gap-2 py-4 text-xs text-[#8C8881]">
      <LoaderCircle :size="14" class="animate-spin" aria-hidden="true" />正在读取伴读记忆
    </div>

    <div v-else-if="memoriesQuery.isError.value" role="alert" class="rounded border border-[#E5E2DC] p-4 text-xs text-[#8B4940]">
      记忆列表暂时无法加载，请稍后重试。
    </div>

    <div
      v-else-if="(memoriesQuery.data.value ?? []).length === 0"
      class="flex items-start gap-3 rounded border border-dashed border-[#D8D4CC] px-4 py-5 text-xs leading-5 text-[#7A7770]"
      data-testid="memory-empty"
    >
      <Brain :size="16" class="mt-0.5 shrink-0 text-[#B8894A]" aria-hidden="true" />
      <p>伴读助手还没有沉淀下长期记忆。多和助手聊几次读过的书，你的关键洞察与跨书线索会出现在这里。</p>
    </div>

    <ul v-else class="space-y-2.5" aria-label="伴读记忆列表">
      <li
        v-for="memory in memoriesQuery.data.value"
        :key="memory.id"
        class="flex items-start justify-between gap-4 rounded border border-[#E5E2DC] bg-[#FCFBF9] p-3.5"
        data-testid="memory-item"
      >
        <div class="min-w-0 flex-1">
          <div class="flex flex-wrap items-center gap-2 text-[11px] text-[#8C8881]">
            <span class="rounded bg-[#F3EBDD] px-1.5 py-0.5 text-[10px] text-[#7A5A2E]">
              {{ MEMORY_TYPE_LABELS[memory.type] ?? memory.type }}
            </span>
            <span>{{ formatSalience(memory.salience) }}</span>
            <span v-if="formatDate(memory.createdAt)">· {{ formatDate(memory.createdAt) }}</span>
          </div>
          <p class="mt-1.5 text-sm leading-6 text-[#1A1918]">{{ memory.content }}</p>
        </div>
        <button
          type="button"
          class="focus-ring inline-flex h-8 shrink-0 items-center gap-1 rounded border border-[#E5E2DC] px-2.5 text-xs text-[#8B4940] hover:border-[#8B4940] disabled:opacity-50"
          :disabled="forgettingId === memory.id"
          :aria-label="`遗忘记忆：${memory.content}`"
          @click="handleForget(memory)"
        >
          <LoaderCircle v-if="forgettingId === memory.id" :size="12" class="animate-spin" aria-hidden="true" />
          <Trash2 v-else :size="12" aria-hidden="true" />
          遗忘
        </button>
      </li>
    </ul>
  </div>
</template>
