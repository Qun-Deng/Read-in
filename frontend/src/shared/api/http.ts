import axios, { type AxiosError, type AxiosRequestConfig } from 'axios'

import type { ApiResult } from '@/shared/types/api'

import { ApiError } from './api-error'
import { getStoredToken } from './token'

declare module 'axios' {
  interface AxiosRequestConfig {
    skipAuth?: boolean
  }
}

let unauthorizedHandler: (() => void) | null = null
let authTokenProvider: () => string | null = getStoredToken

export const http = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL || '/api',
  timeout: 30_000,
  headers: { Accept: 'application/json' },
})

http.interceptors.request.use((config) => {
  const token = authTokenProvider()
  if (token && !config.skipAuth) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  (error: AxiosError<ApiResult<unknown>>) => {
    if (error.response?.status === 401 && !error.config?.skipAuth) {
      notifyUnauthorized(error.config)
    }
    return Promise.reject(toApiError(error))
  },
)

export function setUnauthorizedHandler(handler: (() => void) | null): void {
  unauthorizedHandler = handler
}

export function setAuthTokenProvider(provider: () => string | null): void {
  authTokenProvider = provider
}

export async function apiRequest<T>(config: AxiosRequestConfig): Promise<T> {
  try {
    const response = await http.request<ApiResult<T>>(config)
    const body = response.data
    if (!body || body.code !== 200) {
      if (body?.code === 401) notifyUnauthorized(response.config)
      throw new ApiError(body?.message || '请求失败', body?.code ?? response.status, response.status)
    }
    return body.data
  } catch (error) {
    throw error instanceof ApiError ? error : toApiError(error)
  }
}

function notifyUnauthorized(config?: AxiosRequestConfig): void {
  const token = authTokenProvider()
  if (!token || config?.skipAuth || config?.headers?.Authorization !== `Bearer ${token}`) return
  // The handler synchronously clears the session. Later 401s for it become no-ops,
  // and an old request cannot clear a newer login's token.
  unauthorizedHandler?.()
}

function toApiError(error: unknown): ApiError {
  if (error instanceof ApiError) {
    return error
  }
  if (axios.isAxiosError<ApiResult<unknown>>(error)) {
    const body = error.response?.data
    return new ApiError(
      body?.message || error.message || '网络请求失败',
      body?.code ?? error.response?.status ?? 0,
      error.response?.status,
    )
  }
  return new ApiError(error instanceof Error ? error.message : '网络请求失败')
}
