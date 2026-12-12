import { computed, onScopeDispose, ref, toValue, watch, type MaybeRefOrGetter } from 'vue'

import { getParseStatus, retryBookParse } from './book-api'
import type { ParseJob, ParseJobStatus } from './types'

const terminalStatuses = new Set<ParseJobStatus>(['READY', 'FAILED'])

export interface ParsePollingOptions {
  intervalMs?: number
}

export function useParsePolling(
  bookId: MaybeRefOrGetter<number>,
  options: ParsePollingOptions = {},
) {
  const intervalMs = Math.max(1, options.intervalMs ?? 2_000)
  const job = ref<ParseJob | null>(null)
  const error = ref<unknown>(null)
  const isPolling = ref(false)
  const retrying = ref(false)
  let timer: number | undefined
  let runId = 0
  let requestInFlight = false

  const status = computed<ParseJobStatus | null>(() => job.value?.status ?? null)
  const isTerminal = computed(() => status.value !== null && terminalStatuses.has(status.value))

  function clearTimer(): void {
    if (timer !== undefined) {
      window.clearTimeout(timer)
      timer = undefined
    }
  }

  function stop(): void {
    runId += 1
    isPolling.value = false
    clearTimer()
  }

  function schedule(id: number, currentRun: number): void {
    clearTimer()
    timer = window.setTimeout(() => {
      void poll(id, currentRun)
    }, intervalMs)
  }

  async function poll(id: number, currentRun: number): Promise<void> {
    if (!isPolling.value || requestInFlight || currentRun !== runId) return
    requestInFlight = true
    try {
      const next = await getParseStatus(id)
      if (!isPolling.value || currentRun !== runId) return
      job.value = next
      error.value = null
      if (terminalStatuses.has(next.status)) {
        stop()
      } else {
        schedule(id, currentRun)
      }
    } catch (caught) {
      if (!isPolling.value || currentRun !== runId) return
      error.value = caught
      schedule(id, currentRun)
    } finally {
      requestInFlight = false
    }
  }

  function start(): void {
    stop()
    job.value = null
    error.value = null
    const id = toValue(bookId)
    if (!Number.isFinite(id) || id <= 0) return
    const currentRun = runId
    isPolling.value = true
    void poll(id, currentRun)
  }

  async function retry(): Promise<void> {
    const id = toValue(bookId)
    if (!Number.isFinite(id) || id <= 0 || retrying.value) return
    retrying.value = true
    error.value = null
    try {
      const next = await retryBookParse(id)
      job.value = next
      if (!terminalStatuses.has(next.status)) {
        stop()
        const currentRun = runId
        isPolling.value = true
        schedule(id, currentRun)
      }
    } catch (caught) {
      error.value = caught
      start()
    } finally {
      retrying.value = false
    }
  }

  watch(() => toValue(bookId), start, { immediate: true })
  onScopeDispose(stop)

  return {
    job,
    status,
    error,
    isPolling,
    retrying,
    isTerminal,
    start,
    stop,
    retry,
  }
}
