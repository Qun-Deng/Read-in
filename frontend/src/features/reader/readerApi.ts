import { apiRequest } from '@/shared/api/http'

interface DownloadUrlResponse {
  url: string
}

export interface ReaderBook {
  id: number
  title: string
  fileName: string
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
