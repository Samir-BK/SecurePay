import axios from 'axios'
import { z } from 'zod'
import { apiClient } from '@/api/client'
import { env } from '@/config/env'
import { authResponseSchema, userSchema } from '@/schemas/auth'
import type { LoginRequest, RegisterRequest } from '@/schemas/auth'

// Only these constant auth URLs receive cookies. No bearer defaults or financial POST retry.
const publicClient = axios.create({
  baseURL: env.VITE_API_BASE_URL,
  timeout: 10_000,
  withCredentials: true,
})
let tail: Promise<unknown> = Promise.resolve()
function serialized<T>(operation: () => Promise<T>): Promise<T> {
  const run = () =>
    typeof navigator !== 'undefined' && navigator.locks
      ? navigator.locks.request('securepay-auth', operation)
      : operation()
  const result = tail.catch(() => undefined).then(run)
  tail = result.then(
    () => undefined,
    () => undefined,
  )
  return result
}
async function mutate(
  path: '/auth/login' | '/auth/refresh' | '/auth/logout',
  body?: LoginRequest,
  sessionId?: string,
) {
  const csrf = z
    .object({ token: z.string().min(1) })
    .parse((await publicClient.get('/auth/csrf')).data)
  return publicClient.post(path, body ?? null, {
    headers: {
      'X-CSRF-TOKEN': csrf.token,
      ...(sessionId ? { 'X-Session-Id': sessionId } : {}),
    },
  })
}
export const authApi = {
  login: (input: LoginRequest) =>
    serialized(async () => authResponseSchema.parse((await mutate('/auth/login', input)).data)),
  refresh: (sessionId?: string) =>
    serialized(async () =>
      authResponseSchema.parse((await mutate('/auth/refresh', undefined, sessionId)).data),
    ),
  logout: (sessionId?: string) =>
    serialized(async () => {
      await mutate('/auth/logout', undefined, sessionId)
    }),
  register: async (input: RegisterRequest) =>
    userSchema.parse(
      (await publicClient.post('/auth/register', input, { withCredentials: false })).data,
    ),
  profile: async (signal?: AbortSignal) =>
    userSchema.parse((await apiClient.get('/users/me', signal ? { signal } : {})).data),
}
