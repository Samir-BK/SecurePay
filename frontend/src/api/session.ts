import { CanceledError } from 'axios'
import { apiClient } from '@/api/client'
// Installed per provider; nothing is persisted in browser storage or Axios defaults.
export function bindSession(
  getToken: () => string | null,
  expire: (token: string) => void,
  getRevision: () => number = () => 0,
) {
  const revisions = new WeakMap<object, number>()
  // Bind credentials before yielding, so a queued financial request cannot change actors.
  const request = apiClient.interceptors.request.use(
    (config) => {
      const token = getToken()
      if (!token) throw new CanceledError('Session unavailable')
      // Only relative application requests may receive the bearer credential.
      if (
        !config.url?.startsWith('/') ||
        config.url.startsWith('//') ||
        config.baseURL !== apiClient.defaults.baseURL
      )
        throw new CanceledError('Invalid API target')
      revisions.set(config, getRevision())
      config.headers.set('Authorization', `Bearer ${token}`)
      return config
    },
    (error: unknown) => {
      throw error instanceof Error ? error : new Error('Request failed')
    },
    { synchronous: true },
  )
  const response = apiClient.interceptors.response.use(
    (value) => {
      const token = value.config.headers.get('Authorization')
      if (revisions.get(value.config) !== getRevision() || token !== `Bearer ${getToken()}`)
        throw new CanceledError('Session changed')
      return value
    },
    (error: unknown) => {
      if (typeof error === 'object' && error !== null && 'response' in error && 'config' in error) {
        const e = error as {
          response?: { status?: number }
          config?: { headers?: { get: (name: string) => unknown } }
        }
        const bearer = e.config?.headers?.get('Authorization')
        if (
          e.config &&
          revisions.get(e.config) === getRevision() &&
          e.response?.status === 401 &&
          typeof bearer === 'string'
        )
          expire(bearer.slice(7))
      }
      return Promise.reject(error instanceof Error ? error : new Error('Request failed'))
    },
  )
  return () => {
    apiClient.interceptors.request.eject(request)
    apiClient.interceptors.response.eject(response)
  }
}
export function tokenDeadline(token: string, expiresIn: number) {
  try {
    const part = token.split('.')[1]
    if (!part) throw new Error()
    const payload: unknown = JSON.parse(atob(part.replace(/-/g, '+').replace(/_/g, '/')))
    if (
      typeof payload !== 'object' ||
      payload === null ||
      !('exp' in payload) ||
      typeof payload.exp !== 'number' ||
      !Number.isFinite(payload.exp)
    )
      throw new Error()
    const deadline = Math.min(payload.exp * 1000, Date.now() + expiresIn * 1000)
    if (deadline <= Date.now()) throw new Error()
    return deadline
  } catch {
    throw new Error('Invalid session response')
  }
}
