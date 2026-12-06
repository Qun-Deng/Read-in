import { describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import { deleteBook, getParseStatus, listBooks, updateBookStatus, uploadBook } from './book-api'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

describe('book API', () => {
  it('passes paging, status and keyword filters to the backend', async () => {
    await listBooks({ page: 2, size: 10, status: 'READING', keyword: '三体' })

    expect(apiRequest).toHaveBeenCalledWith({
      method: 'GET',
      url: '/books',
      params: { page: 2, size: 10, status: 'READING', keyword: '三体' },
    })
  })

  it('uploads multipart form data and forwards progress', async () => {
    const file = new File(['PK'], 'book.epub', { type: 'application/epub+zip' })
    const onProgress = vi.fn()
    await uploadBook(file, onProgress)
    const config = vi.mocked(apiRequest).mock.calls.at(-1)![0]
    expect(config).toMatchObject({ method: 'POST', url: '/books/upload', timeout: 120_000 })
    expect(config.data).toBeInstanceOf(FormData)
    expect((config.data as FormData).get('file')).toBe(file)
    config.onUploadProgress?.({ loaded: 5, total: 10, bytes: 5, lengthComputable: true })
    expect(onProgress).toHaveBeenCalledWith(50)
  })

  it('updates status and deletes a book by id', async () => {
    await updateBookStatus(9, 'FINISHED')
    expect(apiRequest).toHaveBeenLastCalledWith({
      method: 'PATCH',
      url: '/books/9/status',
      data: { status: 'FINISHED' },
    })
    await deleteBook(9)
    expect(apiRequest).toHaveBeenLastCalledWith({
      method: 'DELETE',
      url: '/books/9',
    })
  })

  it('loads a parse job status for polling', async () => {
    await getParseStatus(12)
    expect(apiRequest).toHaveBeenLastCalledWith({
      method: 'GET',
      url: '/books/12/parse-status',
    })
  })
})
