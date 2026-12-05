export interface NoteWithBook {
  id: number
  bookId: number
  bookTitle: string
  cfi: string | null
  quote: string | null
  content: string
  createdAt: string
  updatedAt: string
}

export interface UpdateNoteInput {
  cfi?: string | null
  quote?: string | null
  content?: string
}
