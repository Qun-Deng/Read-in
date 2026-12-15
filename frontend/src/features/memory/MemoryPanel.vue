<script setup lang="ts">
import { ref } from 'vue'
import { Brain, Check, FileText, LoaderCircle, Pencil, RefreshCw, Trash2, X } from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import MemoryOrigin from './MemoryOrigin.vue'
import MarkdownContent from '@/shared/markdown/MarkdownContent.vue'

import {
  forgetMemory,
  getMemoryBrief,
  listMemories,
  setMemoryEnabled,
  MEMORY_TYPE_LABELS,
  refreshMemoryBrief,
  updateMemoryBrief,
  type ReaderMemory,
} from './memoryApi'

const queryClient = useQueryClient()
const forgettingId = ref<number | null>(null)
const switching = ref(false)
const confirmRefresh = ref(false)
const forgetTarget = ref<ReaderMemory>()
const errorMessage = ref('')

const editingBrief = ref(false)
const briefDraft = ref('')
const savingBrief = ref(false)
const refreshingBrief = ref(false)
const briefFeedback = ref('')
const briefError = ref('')

const briefQuery = useQuery({
  queryKey: ['reader-memory-brief'],
  queryFn: getMemoryBrief,
})

const memoriesQuery = useQuery({
  queryKey: ['reader-memories'],
  queryFn: listMemories,
})

function formatSalience(value: number): string {
  const pct = Math.round(Math.min(1, Math.max(0, Number(value) || 0)) * 100)
  return `重要度 ${pct}%`
}

function formatDate(iso: string | null | undefined): string {
  if (!iso) return ''
  const parsed = new Date(iso)
  if (Number.isNaN(parsed.getTime())) return ''
  return parsed.toLocaleDateString('zh-CN', { month: 'short', day: 'numeric' })
}

function startEditBrief(): void {
  const current = briefQuery.data.value
  if (!current) return
  briefDraft.value = current.contentMd
  briefError.value = ''
  briefFeedback.value = ''
  editingBrief.value = true
}

function cancelEditBrief(): void {
  editingBrief.value = false
  briefError.value = ''
}

async function saveBrief(): Promise<void> {
  if (savingBrief.value) return
  const content = briefDraft.value.trim()
  if (!content) {
    briefError.value = '记忆简报内容不能为空'
    return
  }
  savingBrief.value = true
  briefError.value = ''
  briefFeedback.value = ''
  try {
    const updated = await updateMemoryBrief(content)
    queryClient.setQueryData(['reader-memory-brief'], updated)
    editingBrief.value = false
    briefFeedback.value = '已保存记忆简报，伴读助手将立即按你的偏好生效。'
  } catch (error) {
    briefError.value = error instanceof ApiError ? error.userMessage : '保存失败，请稍后重试'
  } finally {
    savingBrief.value = false
  }
}

async function handleRefreshBrief(): Promise<void> {
  confirmRefresh.value = false
  if (refreshingBrief.value || savingBrief.value) return
  refreshingBrief.value = true
  briefError.value = ''
  briefFeedback.value = ''
  try {
    const refreshed = await refreshMemoryBrief()
    queryClient.setQueryData(['reader-memory-brief'], refreshed)
    if (editingBrief.value) {
      briefDraft.value = refreshed.contentMd
    }
    briefFeedback.value = '已根据最新阅读记录与长期记忆重新整理（保留了你的显式偏好）。'
  } catch (error) {
    briefError.value = error instanceof ApiError ? error.userMessage : '整理失败，请稍后重试'
  } finally {
    refreshingBrief.value = false
  }
}

async function changeMemory(memory: ReaderMemory, forget = false): Promise<void> {
  if (forgettingId.value !== null || switching.value) return
  forgetTarget.value = undefined
  if (forget) forgettingId.value = memory.id
  else switching.value = true
  errorMessage.value = ''
  try {
    if (forget) await forgetMemory(memory.id)
    else await setMemoryEnabled(memory.id, !!memory.disabled)
    await Promise.all([memoriesQuery.refetch(), briefQuery.refetch()])
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.userMessage : '修改记忆失败，请稍后重试'
  } finally {
    forgettingId.value = null
    switching.value = false
  }
}
</script>

<template>
  <div class="mt-5 space-y-5" data-testid="memory-panel">
    <!-- Editable MEMORY.md Brief Card -->
    <section class="rounded border border-[#E5E2DC] bg-[#FCFBF9] p-4" data-testid="memory-brief-card">
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div class="min-w-0">
          <div class="flex flex-wrap items-center gap-2">
            <FileText :size="15" class="shrink-0 text-[#B8894A]" aria-hidden="true" />
            <h3 class="text-sm font-medium text-[#1A1918]">伴读记忆简报（MEMORY.md）</h3>
            <template v-if="briefQuery.data.value && typeof briefQuery.data.value.contentMd === 'string'">
              <span class="rounded bg-[#F3EBDD] px-1.5 py-0.5 text-[10px] tabular-nums text-[#7A5A2E]" data-testid="memory-brief-version">
                v{{ briefQuery.data.value.version }}
              </span>
              <span class="text-[11px] tabular-nums text-[#8C8881]" data-testid="memory-brief-tokens">
                约 {{ briefQuery.data.value.tokenCount ?? 0 }} tokens
              </span>
              <span v-if="briefQuery.data.value.userEditedAt" class="text-[11px] text-[#5F7F6A]">
                · 你于 {{ formatDate(briefQuery.data.value.userEditedAt) }} 修订
              </span>
            </template>
          </div>
          <p class="mt-1 text-xs leading-5 text-[#7A7770]">
            手写简报独立保留。停用或遗忘自动记忆不会删除手写内容和原会话。
          </p>
        </div>

        <div v-if="briefQuery.data.value && typeof briefQuery.data.value.contentMd === 'string' && !editingBrief" class="flex shrink-0 items-center gap-1.5">
          <button
            type="button"
            class="focus-ring inline-flex h-8 items-center gap-1 rounded border border-[#E5E2DC] px-2.5 text-xs text-[#3F3D39] hover:border-[#1A1918] disabled:opacity-50"
            :disabled="refreshingBrief"
            data-testid="memory-brief-refresh"
            @click="briefQuery.data.value.userEditedAt ? confirmRefresh = true : handleRefreshBrief()"
          >
            <RefreshCw :size="12" :class="refreshingBrief ? 'animate-spin' : ''" aria-hidden="true" />
            {{ refreshingBrief ? '整理中' : '重新整理' }}
          </button>
          <button
            type="button"
            class="focus-ring inline-flex h-8 items-center gap-1 rounded border border-[#B8894A] bg-[#FBF6EC] px-2.5 text-xs text-[#7A5A2E] hover:bg-[#F3EBDD]"
            data-testid="memory-brief-edit"
            :disabled="refreshingBrief"
            @click="startEditBrief"
          >
            <Pencil :size="12" aria-hidden="true" />
            编辑
          </button>
        </div>
      </div>

      <p v-if="briefFeedback" role="status" class="mt-2.5 text-xs text-[#5F7F6A]">{{ briefFeedback }}</p>
      <p v-if="briefError" role="alert" class="mt-2.5 text-xs text-[#8B4940]">{{ briefError }}</p>

      <div v-if="briefQuery.isPending.value" class="mt-3 flex items-center gap-2 py-3 text-xs text-[#8C8881]">
        <LoaderCircle :size="14" class="animate-spin" aria-hidden="true" />正在读取记忆简报
      </div>

      <div v-else-if="briefQuery.isError.value" class="mt-3 flex items-center justify-between gap-3 rounded border border-dashed border-[#E5E2DC] px-3 py-2.5 text-xs text-[#7A7770]">
        <span>记忆简报暂时无法加载。</span>
        <button type="button" class="focus-ring underline underline-offset-4 hover:text-[#1A1918]" @click="briefQuery.refetch()">
          重试
        </button>
      </div>

      <div v-else-if="editingBrief" class="mt-3">
        <label class="block">
          <span class="sr-only">编辑伴读记忆简报（Markdown）</span>
          <textarea
            v-model="briefDraft"
            rows="10"
            maxlength="8000"
            class="focus-ring block w-full resize-y rounded border border-[#B8894A] bg-white p-3 font-mono text-xs leading-6 text-[#1A1918]"
            data-testid="memory-brief-editor"
            :disabled="savingBrief"
          />
        </label>
        <div class="mt-2.5 flex items-center justify-between gap-3">
          <span class="text-[11px] tabular-nums text-[#8C8881]">{{ briefDraft.length }}/8000</span>
          <div class="flex items-center gap-2">
            <button
              type="button"
              class="focus-ring inline-flex h-8 items-center gap-1 rounded border border-[#E5E2DC] px-3 text-xs text-[#5F5C56] hover:border-[#1A1918]"
              :disabled="savingBrief"
              @click="cancelEditBrief"
            >
              <X :size="12" aria-hidden="true" />
              取消
            </button>
            <button
              type="button"
              class="focus-ring inline-flex h-8 items-center gap-1 rounded bg-[#1A1918] px-3 text-xs text-white disabled:opacity-50"
              :disabled="savingBrief"
              data-testid="memory-brief-save"
              @click="saveBrief"
            >
              <LoaderCircle v-if="savingBrief" :size="12" class="animate-spin" aria-hidden="true" />
              <Check v-else :size="12" aria-hidden="true" />
              {{ savingBrief ? '保存中' : '保存简报' }}
            </button>
          </div>
        </div>
      </div>

      <div
        v-else-if="briefQuery.data.value && typeof briefQuery.data.value.contentMd === 'string'"
        class="mt-3 rounded border border-[#EFECE6] bg-white/80 px-3.5 py-3"
        data-testid="memory-brief-content"
      >
        <MarkdownContent :content="briefQuery.data.value.contentMd" size="compact" />
      </div>
    </section>

    <!-- Episodic Memories List -->
    <div>
      <h3 class="mb-3 text-sm font-medium">自动记忆</h3>
      <p v-if="errorMessage" role="alert" class="mb-3 text-xs text-[#8B4940]">{{ errorMessage }}</p>

      <div v-if="memoriesQuery.isPending.value" class="flex items-center gap-2 py-4 text-xs text-[#8C8881]">
        <LoaderCircle :size="14" class="animate-spin" aria-hidden="true" />正在读取伴读记忆
      </div>

      <div v-else-if="memoriesQuery.isError.value" role="alert" class="rounded border border-[#E5E2DC] p-4 text-xs text-[#8B4940]">
        记忆列表暂时无法加载，请稍后重试。
        <button class="underline" @click="memoriesQuery.refetch()">重试</button>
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
              <span v-if="memory.disabled" class="text-[#8B4940]">已停用，不参与召回</span>
              <span v-if="formatDate(memory.createdAt)">· {{ formatDate(memory.createdAt) }}</span>
            </div>
            <p class="mt-1.5 text-sm leading-6 text-[#1A1918]">{{ memory.content }}</p>
            <MemoryOrigin :id="memory.id" />
          </div>
          <button type="button" class="focus-ring h-8 shrink-0 text-xs underline underline-offset-4"
            :disabled="switching || forgettingId !== null" @click="changeMemory(memory)">
            {{ memory.disabled ? '恢复' : '停用' }}
          </button>
          <button
            type="button"
            class="focus-ring inline-flex h-8 shrink-0 items-center gap-1 rounded border border-[#E5E2DC] px-2.5 text-xs text-[#8B4940] hover:border-[#8B4940] disabled:opacity-50"
            :disabled="switching || forgettingId !== null"
            :aria-label="`遗忘记忆：${memory.content}`"
            data-testid="memory-forget-button"
            @click="forgetTarget = memory"
          >
            <LoaderCircle v-if="forgettingId === memory.id" :size="12" class="animate-spin" aria-hidden="true" />
            <Trash2 v-else :size="12" aria-hidden="true" />
            遗忘
          </button>
        </li>
      </ul>
    </div>
    <ConfirmModal :open="confirmRefresh" title="重新整理简报？" confirm-label="确认整理"
      description="仅保留「显式偏好（最高优先级）」段，其余手写内容将替换为最新的自动简报。"
      @cancel="confirmRefresh = false" @confirm="handleRefreshBrief" />
    <ConfirmModal :open="!!forgetTarget" title="遗忘这条记忆？" confirm-label="确认遗忘"
      description="此条记忆将不再召回，无法恢复。暂时不用可选择停用。"
      @cancel="forgetTarget = undefined" @confirm="forgetTarget && changeMemory(forgetTarget, true)" />
  </div>
</template>
