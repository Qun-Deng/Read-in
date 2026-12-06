import { apiRequest } from '@/shared/api/http'
import type { PageResult } from '@/shared/types/api'

import type { Book, BookListParams } from './types'

export function listBooks(params: BookListParams): Promise<PageResult<Book>> {
  return apiRequest({
    method: 'GET',
    url: '/books',
    params,
  })
}
