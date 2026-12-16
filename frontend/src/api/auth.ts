import { apiClient } from '@/api/client'
import { authResponseSchema, userSchema } from '@/schemas/auth'
import type { LoginRequest, RegisterRequest } from '@/schemas/auth'
// Public endpoints deliberately use a separate client: an invalid login must not expire another session.
import axios from 'axios'
import { env } from '@/config/env'
const publicClient = axios.create({
  baseURL: env.VITE_API_BASE_URL,
  timeout: 10_000,
  withCredentials: false,
})
export const authApi = {
  login: async (input: LoginRequest, signal?: AbortSignal) => {
    return authResponseSchema.parse(
      (await publicClient.post('/auth/login', input, signal ? { signal } : {})).data,
    )
  },
  register: async (input: RegisterRequest) => {
    return userSchema.parse((await publicClient.post('/auth/register', input)).data)
  },
  profile: async (signal?: AbortSignal) => {
    return userSchema.parse((await apiClient.get('/users/me', signal ? { signal } : {})).data)
  },
}
