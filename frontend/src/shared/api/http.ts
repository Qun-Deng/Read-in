import axios, { AxiosError, type AxiosRequestConfig } from 'axios'

import type { ApiResult } from '@/shared/types/api'

import { ApiError } from './api-error'
import { getStoredToken } from './token'

type UnauthorizedHandler = () => void

const baseURL = import.meta.env.VITE_API_BASE_URL || '/api'
let unauthorizedHandler: UnauthorizedHandler | null = null
let unauthorizedPending = false

export const http = axios.create({
  baseURL,
  timeout: 30_000,
  headers: {
    Accept: 'application/json',
  },
})

http.interceptors.request.use((config) => {
  const token = getStoredToken()
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  (error: AxiosError<ApiResult<unknown>>) => {
    if (error.response?.status === 401) {
      notifyUnauthorized()
    }
    return Promise.reject(toApiError(error))
  },
)

export function setUnauthorizedHandler(handler: UnauthorizedHandler | null): void {
  unauthorizedHandler = handler
}

export async function apiRequest<T>(config: AxiosRequestConfig): Promise<T> {
  try {
    const response = await http.request<ApiResult<T>>(config)
    const body = response.data
    if (!body || body.code !== 200) {
      throw new ApiError(body?.message || '请求失败', body?.code ?? response.status)
    }
    return body.data
  } catch (error) {
    if (error instanceof ApiError) {
      throw error
    }
    throw toApiError(error)
  }
}

function notifyUnauthorized(): void {
  if (unauthorizedPending || !unauthorizedHandler) {
    return
  }
  unauthorizedPending = true
  try {
    unauthorizedHandler()
  } finally {
    setTimeout(() => {
      unauthorizedPending = false
    }, 250)
  }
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
