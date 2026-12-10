import { apiRequest, http } from '@/shared/api/http'
import { getStoredToken } from '@/shared/api/token'

interface DownloadUrlResponse {
  url: string
}

export interface ReaderBook {
  id: number
  title: string
  fileName: string
  fileSize?: number
}

export interface ReadingProgress {
  cfi: string
  progressPercent: number
  spineIndex?: number | null
  clientUpdatedAt: string
}

export interface UpdateProgressPayload {
  cfi: string
  progressPercent: number
  spineIndex?: number
  clientUpdatedAt: string
}

export interface RecordSessionPayload {
  clientSessionId: string
  startedAt: string
  readDate: string
  durationSeconds: number
  timezoneOffsetMinutes: number
}

export async function getDownloadUrl(bookId: number): Promise<string> {
  const response = await apiRequest<DownloadUrlResponse>({
    method: 'GET',
    url: `/books/${bookId}/url`,
  })
  return toSameOriginStorageUrl(response.url)
}

export async function getBookFile(bookId: number): Promise<Blob> {
  const response = await http.get<Blob>(`/books/${bookId}/file`, {
    responseType: 'blob',
    timeout: 120_000,
  })
  return response.data
}

export async function getBookArrayBuffer(
  bookId: number,
  signal?: AbortSignal,
): Promise<ArrayBuffer> {
  const response = await http.get<ArrayBuffer>(`/books/${bookId}/file`, {
    responseType: 'arraybuffer',
    timeout: 60_000,
    signal,
  })
  return response.data
}

export function getBookInfo(bookId: number): Promise<ReaderBook> {
  return apiRequest({
    method: 'GET',
    url: `/books/${bookId}`,
  })
}

export function getProgress(bookId: number): Promise<ReadingProgress | null> {
  return apiRequest({
    method: 'GET',
    url: `/books/${bookId}/progress`,
  })
}

export function updateProgress(
  bookId: number,
  payload: UpdateProgressPayload,
): Promise<ReadingProgress> {
  return apiRequest({
    method: 'PUT',
    url: `/books/${bookId}/progress`,
    data: payload,
  })
}

export function recordSession(bookId: number, payload: RecordSessionPayload): Promise<unknown> {
  return apiRequest({
    method: 'POST',
    url: `/books/${bookId}/sessions`,
    data: payload,
  })
}

export function recordSessionKeepalive(bookId: number, payload: RecordSessionPayload): void {
  const token = getStoredToken()
  if (!token) return
  const baseURL = import.meta.env.VITE_API_BASE_URL || '/api'
  void fetch(`${baseURL}/books/${bookId}/sessions`, {
    method: 'POST',
    keepalive: true,
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
      Accept: 'application/json',
    },
    body: JSON.stringify(payload),
  }).catch(() => {
    // Unload may cancel keepalive; clientSessionId prevents double-counted retries.
  })
}

export function toSameOriginStorageUrl(url: string): string {
  if (!import.meta.env.DEV) return url
  try {
    const parsed = new URL(url, window.location.origin)
    if ((parsed.hostname === 'localhost' || parsed.hostname === '127.0.0.1') && parsed.port === '8333') {
      return `/storage${parsed.pathname}${parsed.search}`
    }
    return parsed.toString()
  } catch {
    return url
  }
}
