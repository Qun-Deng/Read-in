import { apiRequest, http } from '@/shared/api/http'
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

export function listNotes(bookId: number, page = 1, size = 100): Promise<PageResult<BookNote>> {
  return apiRequest({
    method: 'GET',
    url: `/books/${bookId}/notes`,
    params: { page, size },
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

export async function exportBookNotes(bookId: number): Promise<void> {
  const response = await http.request<Blob>({
    method: 'GET',
    url: `/books/${bookId}/notes/export`,
    responseType: 'blob',
  })
  const fallback = `book-${bookId}-notes.md`
  const filename = parseFilename(
    response.headers['content-disposition'],
    fallback,
  )
  triggerBlobDownload(response.data, filename)
}

export function parseFilename(header: unknown, fallback: string): string {
  const value = Array.isArray(header) ? header[0] : header
  if (typeof value !== 'string') return fallback
  const encoded = value.match(/filename\*=UTF-8''([^;]+)/i)?.[1]
  if (encoded) {
    try {
      return decodeURIComponent(encoded)
    } catch {
      return fallback
    }
  }
  const quoted = value.match(/filename="?([^";]+)"?/i)?.[1]
  return quoted?.trim() || fallback
}

export function triggerBlobDownload(blob: Blob, filename: string): void {
  const objectUrl = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = objectUrl
  link.download = filename
  link.hidden = true
  document.body.appendChild(link)
  try {
    link.click()
  } finally {
    link.remove()
    URL.revokeObjectURL(objectUrl)
  }
}
