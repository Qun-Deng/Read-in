export interface ApiResult<T> {
  code: number
  message: string
  data: T
}

export interface PageResult<T> {
  records: T[]
  page: number
  size: number
  total: number
  pages: number
}
