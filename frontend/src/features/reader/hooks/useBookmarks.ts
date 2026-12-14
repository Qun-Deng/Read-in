import { ref } from 'vue'
import type { RelocateEvent } from '../engine/EpubEngine'

export interface Bookmark {
  cfi: string
  chapter: string
  percentage: number
}

export function useBookmarks(userId: number, bookId: number) {
  const key = 'readin.bookmarks.' + userId + '.' + bookId
  const bookmarks = ref<Bookmark[]>([])
  const storageError = ref(false)
  try {
    const saved = JSON.parse(localStorage.getItem(key) ?? '[]')
    bookmarks.value = saved.filter((item: Bookmark) =>
      typeof item?.cfi === 'string' && item.cfi.startsWith('epubcfi(')
      && typeof item.chapter === 'string' && Number.isFinite(item.percentage))
  } catch { storageError.value = true }

  function save(items: Bookmark[]) {
    bookmarks.value = items
    try {
      localStorage.setItem(key, JSON.stringify(items))
      storageError.value = false
    } catch { storageError.value = true }
  }

  function remove(cfi: string) {
    save(bookmarks.value.filter(item => item.cfi !== cfi))
  }

  function toggle(position: RelocateEvent) {
    const { cfi, chapterTitle, spineIndex, percentage } = position
    if (bookmarks.value.some(item => item.cfi === cfi)) remove(cfi)
    else save([{ cfi, chapter: chapterTitle || '第 ' + spineIndex + ' 节', percentage }, ...bookmarks.value])
  }

  return { bookmarks, storageError, toggle, remove }
}
