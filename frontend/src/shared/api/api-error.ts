export class ApiError extends Error {
  readonly code: number
  readonly status?: number

  constructor(message: string, code = 0, status?: number) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.status = status
  }
}
