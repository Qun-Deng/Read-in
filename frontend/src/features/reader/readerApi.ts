import { apiRequest } from '@/shared/api/http'

interface DownloadUrlResponse {
  url: string
}

export interface ReaderBook {
  id: number
  title: string
  fileName: string
}

export interface ReadingProgress {
  cfi: string
  progressPercent: number
  clientUpdatedAt: string
}

export interface UpdateProgressPayload {
  cfi: string
  progressPercent: number
  clientUpdatedAt: string
}

export async function getDownloadUrl(bookId: number): Promise<string> {
  const response = await apiRequest<DownloadUrlResponse>({
    method: 'GET',
    url: `/books/${bookId}/url`,
  })
  return toSameOriginStorageUrl(response.url)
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
