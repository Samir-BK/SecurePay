import { AxiosError, AxiosHeaders } from 'axios'
import type { AxiosAdapter } from 'axios'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { apiClient } from '@/api/client'
import { bindSession, tokenDeadline } from '@/api/session'
let cleanup = () => {}
afterEach(() => cleanup())
const adapter: AxiosAdapter = (config) =>
  Promise.resolve({ data: {}, status: 200, statusText: 'OK', headers: {}, config })
describe('authenticated transport', () => {
  it('adds bearer only to application requests and ejects on cleanup', async () => {
    cleanup = bindSession(() => 'token', vi.fn())
    const result = await apiClient.get('/users/me', { adapter })
    expect(result.config.headers.get('Authorization')).toBe('Bearer token')
    await expect(apiClient.get('https://outside.test', { adapter })).rejects.toThrow(
      'Invalid API target',
    )
    await expect(apiClient.get('//outside.test', { adapter })).rejects.toThrow()
    cleanup()
    const plain = await apiClient.get('/users/me', { adapter })
    expect(plain.config.headers.get('Authorization')).toBeUndefined()
  })
  it('refuses missing sessions', async () => {
    cleanup = bindSession(() => null, vi.fn())
    await expect(apiClient.get('/users/me', { adapter })).rejects.toThrow('Session unavailable')
  })
  it('expires only the session belonging to a 401 and does not expire on 403', async () => {
    const expire = vi.fn()
    cleanup = bindSession(() => 'old', expire)
    for (const status of [403, 401]) {
      const fail: AxiosAdapter = (config) =>
        Promise.reject(
          new AxiosError('Denied', '', config, null, {
            status,
            statusText: '',
            data: {},
            headers: new AxiosHeaders(),
            config,
          }),
        )
      await expect(apiClient.get('/users/me', { adapter: fail })).rejects.toThrow('Denied')
    }
    expect(expire).toHaveBeenCalledExactlyOnceWith('old')
  })
  it('rejects a stale successful response after logout', async () => {
    let token: string | null = 'old'
    cleanup = bindSession(() => token, vi.fn())
    const stale: AxiosAdapter = (config) => {
      token = null
      return Promise.resolve({ data: {}, status: 200, statusText: '', headers: {}, config })
    }
    await expect(apiClient.get('/users/me', { adapter: stale })).rejects.toThrow('Session changed')
  })
  it('rejects responses from an earlier session even when the JWT is identical', async () => {
    let revision = 1
    const expire = vi.fn()
    cleanup = bindSession(
      () => 'same-token',
      expire,
      () => revision,
    )
    const stale: AxiosAdapter = (config) => {
      revision++
      return Promise.resolve({ data: {}, status: 200, statusText: '', headers: {}, config })
    }
    await expect(apiClient.get('/users/me', { adapter: stale })).rejects.toThrow('Session changed')
    const failed: AxiosAdapter = (config) => {
      revision++
      return Promise.reject(
        new AxiosError('Denied', '', config, null, {
          status: 401,
          statusText: '',
          data: {},
          headers: {},
          config,
        }),
      )
    }
    await expect(apiClient.get('/users/me', { adapter: failed })).rejects.toThrow()
    expect(expire).not.toHaveBeenCalled()
  })
  it('binds a queued request to the session that created it', async () => {
    let token = 'original-session'
    let revision = 1
    let sent: unknown
    cleanup = bindSession(
      () => token,
      vi.fn(),
      () => revision,
    )
    const queued: AxiosAdapter = (config) => {
      sent = config.headers.get('Authorization')
      return Promise.resolve({ data: {}, status: 200, statusText: '', headers: {}, config })
    }
    const request = apiClient.get('/users/me', { adapter: queued })
    token = 'different-session'
    revision++
    await expect(request).rejects.toThrow('Session changed')
    expect(sent).toBe('Bearer original-session')
  })
  it('uses the earliest expiry and rejects invalid or expired tokens', () => {
    const token = (exp: number) => `x.${btoa(JSON.stringify({ exp }))}.x`
    const now = Date.now()
    expect(tokenDeadline(token(Math.floor(now / 1000) + 60), 10)).toBeLessThanOrEqual(now + 10010)
    for (const value of ['invalid', token(0), 'x.e30.x'])
      expect(() => tokenDeadline(value, 60)).toThrow('Invalid session response')
  })
})
