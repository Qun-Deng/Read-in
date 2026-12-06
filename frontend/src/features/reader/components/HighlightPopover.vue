<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { MessageSquareText, StickyNote } from 'lucide-vue-next'

import { ApiError } from '@/shared/api/api-error'

import type { HighlightColor, SelectionEvent } from '../engine/EpubEngine'
import { createNote, type BookNote } from '@/features/note/noteApi'

const props = defineProps<{
  bookId: number
  selection: SelectionEvent
}>()

const emit = defineEmits<{
  created: [note: BookNote]
  close: []
}>()

const colors: { value: HighlightColor; label: string; swatch: string }[] = [
  { value: 'YELLOW', label: '核心观点', swatch: '#EAC54F' },
  { value: 'BLUE', label: '概念定义', swatch: '#689BD0' },
  { value: 'GREEN', label: '实践方法', swatch: '#6CB280' },
  { value: 'RED', label: '存疑 / 反驳', swatch: '#D86C6C' },
]

const root = ref<HTMLElement | null>(null)
const expanded = ref(false)
const selectedColor = ref<HighlightColor>('YELLOW')
const noteContent = ref('')
const saving = ref(false)
const errorMessage = ref('')
const viewport = ref({ width: window.innerWidth, height: window.innerHeight })

const width = computed(() => expanded.value ? 340 : 286)
const estimatedHeight = computed(() => expanded.value ? 214 : 52)
const position = computed(() => {
  const margin = 12
  const center = props.selection.x + props.selection.width / 2
  const left = Math.min(
    viewport.value.width - width.value - margin,
    Math.max(margin, center - width.value / 2),
  )
  const above = props.selection.y - estimatedHeight.value - 10
  const top = above >= margin
    ? above
    : Math.min(
        viewport.value.height - estimatedHeight.value - margin,
        props.selection.y + props.selection.height + 10,
      )
  return { left: `${left}px`, top: `${Math.max(margin, top)}px`, width: `${width.value}px` }
})

function onDocumentPointerDown(event: PointerEvent): void {
  if (!root.value?.contains(event.target as Node)) emit('close')
}

function onDocumentKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') emit('close')
}

function onResize(): void {
  viewport.value = { width: window.innerWidth, height: window.innerHeight }
}

function close(): void {
  emit('close')
}

async function selectColor(color: HighlightColor): Promise<void> {
  selectedColor.value = color
  if (!expanded.value) await save(color, undefined)
}

async function openEditor(): Promise<void> {
  expanded.value = true
}

async function saveSelected(): Promise<void> {
  await save(selectedColor.value, noteContent.value.trim() || undefined)
}

async function save(color: HighlightColor, content?: string): Promise<void> {
  if (saving.value) return
  saving.value = true
  errorMessage.value = ''
  try {
    const note = await createNote(props.bookId, {
      cfiRange: props.selection.cfiRange,
      quoteText: props.selection.quoteText,
      chapterTitle: props.selection.chapterTitle,
      noteContent: content,
      color,
    })
    emit('created', note)
    emit('close')
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.message : '保存失败，请稍后重试'
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  document.addEventListener('pointerdown', onDocumentPointerDown)
  document.addEventListener('keydown', onDocumentKeydown)
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', onDocumentPointerDown)
  document.removeEventListener('keydown', onDocumentKeydown)
  window.removeEventListener('resize', onResize)
})
</script>

<template>
  <div ref="root" class="fixed z-50" :style="position" role="dialog" aria-label="划线与批注">
    <div class="rounded border border-[#D8D4CC] bg-[#FCFBF9] p-2 text-[#1A1918]">
      <div class="flex items-center gap-1.5">
        <button
          v-for="color in colors"
          :key="color.value"
          type="button"
          class="focus-ring grid size-8 place-items-center rounded-full hover:bg-[#F3F1EC]"
          :aria-label="`${color.label}高亮`"
          :title="color.label"
          :aria-pressed="selectedColor === color.value"
          :disabled="saving"
          @click="selectColor(color.value)"
        >
          <span class="size-4 rounded-full border border-black/10" :style="{ backgroundColor: color.swatch }" />
        </button>
        <span class="mx-1 h-5 w-px bg-[#E5E2DC]" aria-hidden="true" />
        <button type="button" class="focus-ring flex h-8 items-center gap-1.5 rounded px-2.5 text-xs hover:bg-[#F3F1EC]" :aria-expanded="expanded" @click="openEditor">
          <MessageSquareText :size="14" aria-hidden="true" />
          批注
        </button>
      </div>

      <div v-if="expanded" class="mt-2 border-t border-[#E5E2DC] pt-2">
        <textarea
          v-model="noteContent"
          rows="3"
          maxlength="10000"
          class="focus-ring block w-full resize-none rounded border border-[#E5E2DC] bg-transparent p-2.5 text-xs leading-5 outline-none placeholder:text-[#9A968F]"
          placeholder="写下你的想法"
        />
        <div class="mt-2 flex items-center justify-between gap-3">
          <p v-if="errorMessage" role="alert" class="text-[10px] text-[#8B4940]">{{ errorMessage }}</p>
          <span v-else class="text-[10px] text-[#8C8881]">{{ colors.find((item) => item.value === selectedColor)?.label }}</span>
          <button type="button" class="focus-ring inline-flex h-8 items-center gap-1.5 rounded bg-[#1A1918] px-3 text-xs text-white disabled:opacity-60" :disabled="saving" @click="saveSelected">
            <StickyNote :size="13" aria-hidden="true" />
            {{ saving ? '保存中' : '保存' }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>
