import { apiRequest, http } from '@/shared/api/http'
import { getStoredToken } from '@/shared/api/token'

import { loadCachedBookFile, saveCachedBookFile } from './engine/bookFileCache'

const inflightBuffers = new Map<number, Promise<ArrayBuffer>>()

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
  lastReadAt?: string | null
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
  options?: { expectedFileSize?: number },
): Promise<ArrayBuffer> {
  const cached = await loadCachedBookFile(bookId)
  if (signal?.aborted) {
    throw new DOMException('Aborted', 'AbortError')
  }
  if (cached && (!options?.expectedFileSize || cached.fileSize === options.expectedFileSize)) {
    return cached.buffer
  }

  const inflight = inflightBuffers.get(bookId)
  if (inflight) {
    const buffer = await raceAbort(inflight, signal)
    return buffer.slice(0)
  }

  const requestConfig: Parameters<typeof http.get>[1] = cached?.etag
    ? {
        responseType: 'arraybuffer',
        timeout: 60_000,
        signal,
        headers: { 'If-None-Match': cached.etag },
        validateStatus: (status: number) => (status >= 200 && status < 300) || status === 304,
      }
    : {
        responseType: 'arraybuffer',
        timeout: 60_000,
        signal,
      }

  const response = await http.get<ArrayBuffer>(`/books/${bookId}/file`, requestConfig)
  if (response.status === 304 && cached) {
    return cached.buffer
  }
  const buffer = response.data
  const etag = typeof response.headers?.etag === 'string' ? response.headers.etag : null
  if (buffer instanceof ArrayBuffer && buffer.byteLength > 0) {
    void saveCachedBookFile({
      bookId,
      fileSize: buffer.byteLength,
      etag,
      buffer,
    })
  }
  return buffer
}

/** Warms the IndexedDB EPUB cache in the background on bookshelf hover/focus so opening feels instant. */
export function prefetchBookFile(bookId: number, expectedFileSize?: number): void {
  if (!Number.isFinite(bookId) || bookId <= 0 || inflightBuffers.has(bookId)) return
  const task = (async () => {
    const cached = await loadCachedBookFile(bookId)
    if (cached && (!expectedFileSize || cached.fileSize === expectedFileSize)) {
      return cached.buffer
    }
    const response = await http.get<ArrayBuffer>(`/books/${bookId}/file`, {
      responseType: 'arraybuffer',
      timeout: 60_000,
    })
    const buffer = response.data
    const etag = typeof response.headers?.etag === 'string' ? response.headers.etag : null
    if (buffer instanceof ArrayBuffer && buffer.byteLength > 0) {
      await saveCachedBookFile({ bookId, fileSize: buffer.byteLength, etag, buffer })
    }
    return buffer
  })()
  inflightBuffers.set(bookId, task)
  void task.catch(() => undefined).finally(() => {
    if (inflightBuffers.get(bookId) === task) {
      inflightBuffers.delete(bookId)
    }
  })
}

function raceAbort<T>(promise: Promise<T>, signal?: AbortSignal): Promise<T> {
  if (!signal) return promise
  if (signal.aborted) return Promise.reject(new DOMException('Aborted', 'AbortError'))
  return new Promise<T>((resolve, reject) => {
    const onAbort = () => reject(new DOMException('Aborted', 'AbortError'))
    signal.addEventListener('abort', onAbort, { once: true })
    promise.then(
      (value) => {
        signal.removeEventListener('abort', onAbort)
        resolve(value)
      },
      (error) => {
        signal.removeEventListener('abort', onAbort)
        reject(error)
      },
    )
  })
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
