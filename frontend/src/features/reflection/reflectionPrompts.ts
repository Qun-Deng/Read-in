import { ref } from 'vue'

import type { RelocateEvent } from '@/features/reader/engine/EpubEngine'

const ENABLED_KEY = 'readin.reflection.prompts'
const promptedKey = (bookId: number) => `readin.reflection.prompted.${bookId}`

/** Book-end threshold: epub.js rarely reports exactly 100 on the last page. */
export const BOOK_END_PERCENT = 99

export type ReflectionPrompt =
  | { kind: 'chapter'; spineIndex: number; chapterTitle: string }
  | { kind: 'book' }

/**
 * Decides whether moving from `prev` to `next` just finished something worth a reflection:
 * the whole book (reaching the end) or a chapter (turning forward into the next spine item).
 * Jumps (TOC, search) skip more than one spine item and never prompt.
 */
export function detectReflectionPrompt(prev: RelocateEvent | null, next: RelocateEvent): ReflectionPrompt | null {
  if (!prev) return null
  if (next.percentage >= BOOK_END_PERCENT && prev.percentage < BOOK_END_PERCENT) return { kind: 'book' }
  if (next.spineIndex === prev.spineIndex + 1 && prev.chapterTitle.trim()) {
    return { kind: 'chapter', spineIndex: prev.spineIndex, chapterTitle: prev.chapterTitle.trim() }
  }
  return null
}

function readJson<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key)
    return raw === null ? fallback : (JSON.parse(raw) as T)
  } catch {
    return fallback
  }
}

function write(key: string, value: string): void {
  try {
    localStorage.setItem(key, value)
  } catch {
    // Prompts still work for this session if storage is blocked.
  }
}

/** The on/off switch shared by the reader and 个人设置. */
export function useReflectionPromptSetting() {
  const enabled = ref(readJson<string>(ENABLED_KEY, 'on') !== 'off')
  function setEnabled(value: boolean): void {
    enabled.value = value
    write(ENABLED_KEY, JSON.stringify(value ? 'on' : 'off'))
  }
  return { enabled, setEnabled }
}

/** Tracks which chapters (and the book end) have already been offered, so each is asked once. */
export function useReflectionPrompts(bookId: number) {
  const { enabled } = useReflectionPromptSetting()
  const prompted = new Set(readJson<(number | 'book')[]>(promptedKey(bookId), []))
  const current = ref<ReflectionPrompt | null>(null)

  function observe(prev: RelocateEvent | null, next: RelocateEvent): void {
    if (!enabled.value || current.value) return
    const prompt = detectReflectionPrompt(prev, next)
    if (!prompt) return
    const key = prompt.kind === 'book' ? 'book' : prompt.spineIndex
    if (prompted.has(key)) return
    prompted.add(key)
    write(promptedKey(bookId), JSON.stringify([...prompted]))
    current.value = prompt
  }

  function dismiss(): void {
    current.value = null
  }

  return { prompt: current, observe, dismiss }
}
