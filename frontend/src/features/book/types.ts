export type ReadingStatus = 'UNREAD' | 'READING' | 'FINISHED'

export interface Book {
  id: number
  title: string
  author?: string | null
  fileName: string
  fileSize: number
  status: ReadingStatus
  createdAt: string
}

export interface BookListParams {
  page: number
  size: number
  status?: ReadingStatus
  keyword?: string
}
