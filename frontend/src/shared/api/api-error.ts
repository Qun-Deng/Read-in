export class ApiError extends Error {
  readonly code: number
  readonly status?: number

  // Keep the original message for domain-specific conflict handling.
  get userMessage(): string {
    if (/\p{Script=Han}/u.test(this.message)) return this.message
    if (/username already exists/i.test(this.message)) return '用户名已被使用，请更换后重试'
    if (/duplicate|already (?:uploaded|exists)/i.test(this.message)) return '内容已存在，请勿重复提交'
    if (/timeout|timed out/i.test(this.message)) return '请求超时，请稍后重试'
    switch (this.code || this.status) {
      case 400: return '提交的内容有误，请检查后重试'
      case 401: return '登录已失效，请重新登录'
      case 403: return '没有权限执行此操作'
      case 404: return '内容不存在或已删除'
      case 409: return '内容状态已变化，请刷新后重试'
      case 410: return '请求已失效，请重新发起'
      case 413: return '文件过大，请选择较小的文件'
      case 429: return '操作过于频繁，请稍后重试'
      case 504: return '请求超时，请稍后重试'
      default: return this.code ? '服务暂时不可用，请稍后重试' : '网络连接失败，请稍后重试'
    }
  }

  constructor(message: string, code = 0, status?: number) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.status = status
  }
}
