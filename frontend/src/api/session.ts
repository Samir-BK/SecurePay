import { CanceledError, isAxiosError } from 'axios'
import type { InternalAxiosRequestConfig } from 'axios'
import { apiClient } from '@/api/client'
// Installed per provider; nothing is persisted in browser storage or Axios defaults.
export function bindSession(
  getToken: () => string | null,
  expire: (token: string) => void,
  getRevision: () => number = () => 0,
  renew?: () => Promise<void>,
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
      if (
        revisions.get(value.config) !== getRevision() ||
        !getToken() ||
        (!renew && token !== `Bearer ${getToken()}`)
      )
        throw new CanceledError('Session changed')
      return value
    },
    async (error: unknown) => {
      if (isAxiosError(error) && error.config && error.response?.status === 401) {
        const config = error.config as InternalAxiosRequestConfig & { _sessionRetried?: boolean }
        const revision = revisions.get(config)
        const bearer = config.headers.get('Authorization')
        if (revision === getRevision() && typeof bearer === 'string') {
          if (renew && !config._sessionRetried) {
            try {
              if (bearer === `Bearer ${getToken()}`) await renew()
              if (revision !== getRevision() || !getToken())
                throw new CanceledError('Session changed')
              // GET is read-only. Mutations always return the original failure to recovery UI.
              if (config.method === 'get' || config.method === 'head')
                return apiClient.request({ ...config, _sessionRetried: true } as typeof config)
            } catch {
              if (revision === getRevision() && bearer === `Bearer ${getToken()}`)
                expire(bearer.slice(7))
            }
          } else if (bearer === `Bearer ${getToken()}`) expire(bearer.slice(7))
        }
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

export function tokenSessionId(token: string): string {
  try {
    const part = token.split('.')[1]
    if (!part) throw new Error()
    const value: unknown = JSON.parse(atob(part.replace(/-/g, '+').replace(/_/g, '/')))
    if (
      typeof value !== 'object' ||
      value === null ||
      !('sid' in value) ||
      typeof value.sid !== 'string' ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value.sid)
    )
      throw new Error()
    return value.sid
  } catch {
    throw new Error('Invalid session response')
  }
}
