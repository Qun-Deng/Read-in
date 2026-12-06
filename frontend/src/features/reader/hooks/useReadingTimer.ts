import { onUnmounted, watch, type Ref } from 'vue'

import { recordSession, recordSessionKeepalive, type RecordSessionPayload } from '../readerApi'

const IDLE_TIMEOUT_MS = 5 * 60_000
const AUTO_FLUSH_INTERVAL_MS = 60_000
const KEEPALIVE_MIN_SECONDS = 5

export function useReadingTimer(bookId: number, active: Ref<boolean>) {
  let segmentStartedAt: number | null = null
  let unsentMs = 0
  let lastActivityAt = Date.now()
  let inFlight = false

  function shouldCount(now = Date.now()): boolean {
    return active.value
      && document.visibilityState === 'visible'
      && now - lastActivityAt < IDLE_TIMEOUT_MS
  }

  function captureSegment(now = Date.now()): void {
    if (segmentStartedAt !== null) {
      unsentMs += Math.max(0, now - segmentStartedAt)
    }
    segmentStartedAt = shouldCount(now) ? now : null
  }

  function markActivity(): void {
    lastActivityAt = Date.now()
    if (active.value && segmentStartedAt === null) segmentStartedAt = lastActivityAt
  }

  async function flush(keepalive = false): Promise<void> {
    captureSegment()
    const seconds = Math.floor(unsentMs / 1_000)
    if (seconds < 1 || inFlight) return
    if (keepalive && seconds < KEEPALIVE_MIN_SECONDS) return

    const payload = buildSessionPayload(seconds, new Date())
    unsentMs -= seconds * 1_000
    if (keepalive) {
      recordSessionKeepalive(bookId, payload)
      return
    }

    inFlight = true
    try {
      await recordSession(bookId, payload)
    } catch {
      unsentMs += seconds * 1_000
    } finally {
      inFlight = false
    }
  }

  function onVisibilityChange(): void {
    if (document.visibilityState === 'hidden') {
      captureSegment()
      void flush(true)
    } else {
      markActivity()
    }
  }

  function onPageHide(): void {
    captureSegment()
    void flush(true)
  }

  function tick(): void {
    if (!shouldCount()) captureSegment()
    void flush()
  }

  watch(active, (enabled) => {
    if (enabled) markActivity()
    else captureSegment()
  }, { immediate: true })

  document.addEventListener('visibilitychange', onVisibilityChange)
  window.addEventListener('pagehide', onPageHide)
  window.addEventListener('pointerdown', markActivity, { passive: true })
  window.addEventListener('keydown', markActivity)
  window.addEventListener('scroll', markActivity, { passive: true })
  const interval = window.setInterval(tick, AUTO_FLUSH_INTERVAL_MS)

  onUnmounted(() => {
    window.clearInterval(interval)
    document.removeEventListener('visibilitychange', onVisibilityChange)
    window.removeEventListener('pagehide', onPageHide)
    window.removeEventListener('pointerdown', markActivity)
    window.removeEventListener('keydown', markActivity)
    window.removeEventListener('scroll', markActivity)
    captureSegment()
    void flush(true)
  })

  return { flush, markActivity }
}

export function buildSessionPayload(
  durationSeconds: number,
  now = new Date(),
  clientSessionId = crypto.randomUUID(),
): RecordSessionPayload {
  const startedAt = new Date(now.getTime() - durationSeconds * 1_000)
  return {
    clientSessionId,
    startedAt: startedAt.toISOString(),
    readDate: localDate(startedAt),
    durationSeconds: Math.min(7_200, durationSeconds),
    timezoneOffsetMinutes: -startedAt.getTimezoneOffset(),
  }
}

export function localDate(date: Date): string {
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}
