import { ApiError } from '@/shared/api/api-error'
import { apiRequest, http } from '@/shared/api/http'
import type { PageResult } from '@/shared/types/api'

import type { Book, BookListParams, ParseJob, ReadingProgress, ReadingStatus } from './types'

export const bookApi = {
  list(params: BookListParams) {
    return apiRequest<PageResult<Book>>({
      method: 'GET',
      url: '/books',
      params,
    })
  },

  upload(file: File) {
    const form = new FormData()
    form.append('file', file)
    return apiRequest<Book>({
      method: 'POST',
      url: '/books/upload',
      data: form,
      timeout: 120_000,
    })
  },

  get(bookId: number) {
    return apiRequest<Book>({
      method: 'GET',
      url: `/books/${bookId}`,
    })
  },

  updateStatus(bookId: number, status: ReadingStatus) {
    return apiRequest<Book>({
      method: 'PATCH',
      url: `/books/${bookId}/status`,
      data: { status },
    })
  },

  delete(bookId: number) {
    return apiRequest<void>({
      method: 'DELETE',
      url: `/books/${bookId}`,
    })
  },

  downloadUrl(bookId: number) {
    return apiRequest<{ url: string }>({
      method: 'GET',
      url: `/books/${bookId}/url`,
    })
  },

  async file(bookId: number): Promise<ArrayBuffer> {
    const response = await http.get<ArrayBuffer>(`/books/${bookId}/file`, {
      responseType: 'arraybuffer',
      timeout: 120_000,
    })
    return response.data
  },

  async parseStatus(bookId: number): Promise<ParseJob | null> {
    try {
      return await apiRequest<ParseJob>({
        method: 'GET',
        url: `/books/${bookId}/parse-status`,
      })
    } catch (error) {
      if (error instanceof ApiError && error.code === 404) {
        return null
      }
      throw error
    }
  },

  retryParse(bookId: number) {
    return apiRequest<ParseJob>({
      method: 'POST',
      url: `/books/${bookId}/parse-retry`,
    })
  },

  progress(bookId: number) {
    return apiRequest<ReadingProgress | null>({
      method: 'GET',
      url: `/books/${bookId}/progress`,
    })
  },
}
