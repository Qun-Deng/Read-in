import { onBeforeUnmount, ref } from 'vue'
import { useQueryClient } from '@tanstack/vue-query'

import { readingApi, type UpdateProgressPayload } from '../reading-api'

export function useProgressSync(bookId: number) {
  const queryClient = useQueryClient()
  const syncing = ref(false)
  let timer: number | undefined
  let latest: UpdateProgressPayload | null = null

  function schedule(cfi: string, percentage: number): void {
    latest = {
      cfi,
      progressPercent: Math.min(100, Math.max(0, Number(percentage.toFixed(2)))),
      clientUpdatedAt: new Date().toISOString(),
    }
    window.clearTimeout(timer)
    timer = window.setTimeout(() => {
      void flush()
    }, 1_500)
  }

  async function flush(): Promise<void> {
    window.clearTimeout(timer)
    if (!latest || syncing.value) {
      return
    }
    const payload = latest
    latest = null
    syncing.value = true
    try {
      await readingApi.updateProgress(bookId, payload)
      await queryClient.invalidateQueries({ queryKey: ['book-details'] })
    } catch {
      if (!latest) {
        latest = payload
      }
    } finally {
      syncing.value = false
      if (latest) {
        timer = window.setTimeout(() => {
          void flush()
        }, 3_000)
      }
    }
  }

  onBeforeUnmount(() => {
    window.clearTimeout(timer)
    if (latest) {
      void readingApi.updateProgress(bookId, latest).catch(() => undefined)
    }
  })

  return {
    syncing,
    schedule,
    flush,
  }
}
