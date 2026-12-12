export type ReadingStatus = 'UNREAD' | 'READING' | 'FINISHED'
export type ParseJobStatus = 'PENDING' | 'PARSING' | 'INDEXING' | 'READY' | 'FAILED'

export interface Book {
  id: number
  title: string
  author: string | null
  fileName: string
  fileSize: number
  status: ReadingStatus
  createdAt: string
  parseStatus?: ParseJobStatus | null
}

export interface BookListParams {
  page: number
  size: number
  status?: ReadingStatus
  keyword?: string
}

export interface ParseJob {
  id: number
  bookId: number
  status: ParseJobStatus
  totalChunks: number
  errorMessage: string | null
  attemptCount: number
  createdAt: string
  updatedAt: string
}
