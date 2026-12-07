import { onUnmounted, ref } from 'vue'
import { useQueryClient } from '@tanstack/vue-query'

import { updateProgress, type UpdateProgressPayload } from '../readerApi'

const DEBOUNCE_MS = 3_000

export function useProgressSync(bookId: number) {
  const queryClient = useQueryClient()
  const syncing = ref(false)
  let timer: number | undefined
  let latest: UpdateProgressPayload | null = null

  function schedule(cfi: string, percentage: number, spineIndex: number): void {
    latest = {
      cfi,
      progressPercent: Math.min(100, Math.max(0, Number(percentage.toFixed(2)))),
      spineIndex,
      clientUpdatedAt: new Date().toISOString(),
    }
    window.clearTimeout(timer)
    timer = window.setTimeout(() => {
      void flush()
    }, DEBOUNCE_MS)
  }

  async function flush(): Promise<void> {
    window.clearTimeout(timer)
    if (!latest || syncing.value) return
    const payload = latest
    latest = null
    syncing.value = true
    try {
      await updateProgress(bookId, payload)
      await queryClient.invalidateQueries({ queryKey: ['bookshelf'] })
    } catch {
      if (!latest) latest = payload
    } finally {
      syncing.value = false
    }
  }

  onUnmounted(() => {
    window.clearTimeout(timer)
    if (latest) void updateProgress(bookId, latest).catch(() => undefined)
  })

  return { syncing, schedule, flush }
}
