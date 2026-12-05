import { apiRequest } from '@/shared/api/http'

import type { LoginRequest, LoginResponse, RegisterRequest, UserInfo } from './types'

export const authApi = {
  login(payload: LoginRequest) {
    return apiRequest<LoginResponse>({
      method: 'POST',
      url: '/auth/login',
      data: payload,
    })
  },

  register(payload: RegisterRequest) {
    return apiRequest<void>({
      method: 'POST',
      url: '/auth/register',
      data: payload,
    })
  },

  me() {
    return apiRequest<UserInfo>({
      method: 'GET',
      url: '/auth/me',
    })
  },
}
