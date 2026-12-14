import { apiRequest } from '@/shared/api/http'

export interface Credentials {
  username: string
  password: string
}

export interface RegisterRequest extends Credentials {
  nickname?: string
}

export interface UserInfo {
  userId: number
  username: string
  nickname: string | null
}

export interface LoginResponse extends UserInfo {
  token: string
}

export function register(request: RegisterRequest): Promise<void> {
  return apiRequest({ method: 'POST', url: '/auth/register', data: request, skipAuth: true })
}

export function login(request: Credentials): Promise<LoginResponse> {
  return apiRequest({ method: 'POST', url: '/auth/login', data: request, skipAuth: true })
}

export function getCurrentUser(): Promise<UserInfo> {
  return apiRequest({ method: 'GET', url: '/auth/me' })
}

export function renewLogin(): Promise<string | null> {
  return apiRequest({ method: 'POST', url: '/auth/renew' })
}
