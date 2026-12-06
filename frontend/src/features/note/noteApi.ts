import { apiRequest } from '@/shared/api/http'
import type { PageResult } from '@/shared/types/api'
import type { HighlightColor } from '@/features/reader/engine/EpubEngine'

export interface BookNote {
  id: number
  bookId: number
  cfiRange: string
  quoteText: string
  chapterTitle: string | null
  noteContent: string | null
  color: HighlightColor
  createdAt: string
  updatedAt: string
}

export interface CreateNotePayload {
  cfiRange: string
  quoteText: string
  chapterTitle?: string
  noteContent?: string
  color: HighlightColor
}

export interface UpdateNotePayload {
  noteContent: string | null
  color: HighlightColor
}

export interface CrossBookNote {
  id: number
  bookId: number
  bookTitle: string
  cfiRange: string
  chapterTitle: string | null
  quoteText: string
  noteContent: string | null
  color: HighlightColor
  createdAt: string
}

export interface NoteSearchParams {
  page: number
  size: number
  keyword?: string
  color?: HighlightColor
  bookId?: number
}

export function createNote(bookId: number, payload: CreateNotePayload): Promise<BookNote> {
  return apiRequest({
    method: 'POST',
    url: `/books/${bookId}/notes`,
    data: payload,
  })
}

export function listNotes(bookId: number): Promise<PageResult<BookNote>> {
  return apiRequest({
    method: 'GET',
    url: `/books/${bookId}/notes`,
    params: { page: 1, size: 100 },
  })
}

export function searchNotes(params: NoteSearchParams): Promise<PageResult<CrossBookNote>> {
  return apiRequest({
    method: 'GET',
    url: '/notes',
    params,
  })
}

export function updateNote(noteId: number, payload: UpdateNotePayload): Promise<BookNote> {
  return apiRequest({
    method: 'PATCH',
    url: `/notes/${noteId}`,
    data: payload,
  })
}

export function deleteNote(noteId: number): Promise<void> {
  return apiRequest({
    method: 'DELETE',
    url: `/notes/${noteId}`,
  })
}
