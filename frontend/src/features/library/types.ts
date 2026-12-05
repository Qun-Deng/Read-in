export type ReadingStatus = 'UNREAD' | 'READING' | 'FINISHED'
export type ParseStatus = 'PENDING' | 'PARSING' | 'INDEXING' | 'READY' | 'FAILED'

export interface Book {
  id: number
  title: string
  fileName: string
  fileSize: number
  status: ReadingStatus
  createdAt: string
}

export interface ParseJob {
  id: number
  bookId: number
  status: ParseStatus
  totalChunks: number
  errorMessage: string | null
  attemptCount: number
  createdAt: string
  updatedAt: string
}

export interface ReadingProgress {
  bookId: number
  cfi: string
  progressPercent: number
  clientUpdatedAt: string
  updatedAt: string
}

export interface BookDetailState {
  parse: ParseJob | null
  progress: ReadingProgress | null
}

export interface BookListParams {
  page: number
  size: number
  status?: ReadingStatus
  keyword?: string
}
