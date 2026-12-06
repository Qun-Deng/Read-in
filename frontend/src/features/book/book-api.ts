import { apiRequest } from '@/shared/api/http'
import type { PageResult } from '@/shared/types/api'

import type { Book, BookListParams, ReadingStatus } from './types'

export function listBooks(params: BookListParams): Promise<PageResult<Book>> {
  return apiRequest({
    method: 'GET',
    url: '/books',
    params,
  })
}

export function uploadBook(file: File, onProgress?: (percent: number) => void): Promise<Book> {
  const form = new FormData()
  form.append('file', file)
  return apiRequest({
    method: 'POST',
    url: '/books/upload',
    data: form,
    timeout: 120_000,
    onUploadProgress: (event) => {
      if (!event.total || !onProgress) return
      onProgress(Math.min(100, Math.round((event.loaded / event.total) * 100)))
    },
  })
}

export function updateBookStatus(bookId: number, status: ReadingStatus): Promise<Book> {
  return apiRequest({
    method: 'PATCH',
    url: `/books/${bookId}/status`,
    data: { status },
  })
}

export function deleteBook(bookId: number): Promise<void> {
  return apiRequest({
    method: 'DELETE',
    url: `/books/${bookId}`,
  })
}
