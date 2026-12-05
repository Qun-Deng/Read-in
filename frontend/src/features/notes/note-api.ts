import { apiRequest } from '@/shared/api/http'
import type { PageResult } from '@/shared/types/api'

import type { NoteWithBook, UpdateNoteInput } from './types'

export const noteApi = {
  list(params: { page: number; size: number; keyword?: string; bookId?: number }) {
    return apiRequest<PageResult<NoteWithBook>>({
      method: 'GET',
      url: '/notes',
      params,
    })
  },

  update(noteId: number, payload: UpdateNoteInput) {
    return apiRequest<NoteWithBook>({
      method: 'PATCH',
      url: `/notes/${noteId}`,
      data: payload,
    })
  },

  delete(noteId: number) {
    return apiRequest<void>({
      method: 'DELETE',
      url: `/notes/${noteId}`,
    })
  },
}
