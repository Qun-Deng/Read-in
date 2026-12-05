export interface UserInfo {
  userId: number
  username: string
  nickname: string | null
}

export interface LoginRequest {
  username: string
  password: string
}

export interface RegisterRequest extends LoginRequest {
  nickname?: string
}

export interface LoginResponse extends UserInfo {
  token: string
}
