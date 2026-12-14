import { onUnmounted, ref } from 'vue'
import { useQueryClient } from '@tanstack/vue-query'

import { updateProgress, type ReadingProgress, type UpdateProgressPayload } from '../readerApi'

const RETRIES = [3000, 10000, 30000]

export function useProgressSync(bookId: number, currentUser: () => number | undefined) {
  const queryClient = useQueryClient()
  const owner = currentUser()
  const key = 'readin.progress.' + owner + '.' + bookId
  const unsynced = ref(false)
  let timer: number | undefined
  let latest: UpdateProgressPayload | null = null
  let pending: Promise<void> | undefined
  let retries = 0
  let closed = false

  function stored(): UpdateProgressPayload | null {
    try {
      const saved = JSON.parse(localStorage.getItem(key) ?? 'null')
      if (typeof saved?.cfi === 'string' && saved.cfi && Number.isFinite(saved.progressPercent)
        && Number.isFinite(Date.parse(saved.clientUpdatedAt))) return saved
    } catch { /* In-memory sync still works without storage. */ }
    return null
  }

  function forget(payload: UpdateProgressPayload) {
    try {
      const saved = stored()
      if (saved?.clientUpdatedAt === payload.clientUpdatedAt && saved.cfi === payload.cfi) {
        localStorage.removeItem(key)
      }
    } catch { /* Compare against remote progress on the next open. */ }
  }

  function restore(remote: ReadingProgress | null): ReadingProgress | null {
    const saved = owner && stored()
    if (!saved) return remote
    if (remote && Date.parse(remote.clientUpdatedAt) >= Date.parse(saved.clientUpdatedAt)) {
      forget(saved)
      return remote
    }
    latest = saved
    void flush()
    return saved
  }

  function schedule(cfi: string, percentage: number, spineIndex: number): void {
    if (closed || !owner || currentUser() !== owner) return
    latest = {
      cfi,
      progressPercent: Math.min(100, Math.max(0, Number(percentage.toFixed(2)))),
      spineIndex,
      clientUpdatedAt: new Date().toISOString(),
    }
    try { localStorage.setItem(key, JSON.stringify(latest)) } catch { /* Retry in memory. */ }
    retries = 0
    window.clearTimeout(timer)
    timer = window.setTimeout(flush, 3000)
  }

  async function drain() {
    // A second turn may arrive while the first PUT is in flight, including during exit.
    while (latest && owner && currentUser() === owner) {
      const payload = latest
      try {
        await updateProgress(bookId, payload)
      } catch {
        if (latest !== payload) continue
        unsynced.value = true
        if (!closed && retries < RETRIES.length) timer = window.setTimeout(flush, RETRIES[retries++])
        return
      }
      forget(payload)
      if (latest === payload) latest = null
      retries = 0
      unsynced.value = false
      if (currentUser() === owner) {
        void queryClient.invalidateQueries({ queryKey: ['bookshelf'] })
        void queryClient.invalidateQueries({ queryKey: ['home'] })
        void queryClient.invalidateQueries({ queryKey: ['plan-candidate-books'] })
      }
    }
  }

  function flush(): Promise<void> {
    window.clearTimeout(timer)
    if (!pending && latest) pending = drain().finally(() => { pending = undefined })
    return pending ?? Promise.resolve()
  }

  function retry() {
    retries = 0
    void flush()
  }

  window.addEventListener('online', retry)
  window.addEventListener('pagehide', flush)
  onUnmounted(() => {
    closed = true
    window.removeEventListener('online', retry)
    window.removeEventListener('pagehide', flush)
    void flush()
  })

  return { unsynced, schedule, flush, retry, restore }
}
