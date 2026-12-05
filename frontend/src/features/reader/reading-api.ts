import { getStoredToken } from '@/shared/api/token'
import { apiRequest } from '@/shared/api/http'

import type { ReadingProgress } from '@/features/library/types'

export interface UpdateProgressPayload {
  cfi: string
  progressPercent: number
  clientUpdatedAt: string
}

export interface RecordSessionPayload {
  clientSessionId: string
  startedAt: string
  readDate: string
  durationSeconds: number
}

export const readingApi = {
  getProgress(bookId: number) {
    return apiRequest<ReadingProgress | null>({
      method: 'GET',
      url: `/books/${bookId}/progress`,
    })
  },

  updateProgress(bookId: number, payload: UpdateProgressPayload) {
    return apiRequest<ReadingProgress>({
      method: 'PUT',
      url: `/books/${bookId}/progress`,
      data: payload,
    })
  },

  recordSession(bookId: number, payload: RecordSessionPayload) {
    return apiRequest<unknown>({
      method: 'POST',
      url: `/books/${bookId}/sessions`,
      data: payload,
    })
  },

  recordSessionOnPageHide(bookId: number, payload: RecordSessionPayload): void {
    const token = getStoredToken()
    if (!token) {
      return
    }
    const baseURL = import.meta.env.VITE_API_BASE_URL || '/api'
    void fetch(`${baseURL}/books/${bookId}/sessions`, {
      method: 'POST',
      keepalive: true,
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
        Accept: 'application/json',
      },
      body: JSON.stringify(payload),
    }).catch(() => {
      // Page unload can cancel keepalive requests; the idempotency key prevents double counting.
    })
  },
}
