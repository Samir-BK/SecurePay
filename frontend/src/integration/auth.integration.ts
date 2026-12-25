import { describe, expect, it } from 'vitest'
import { authApi } from '@/api/auth'
import { apiClient } from '@/api/client'
import { bindSession, tokenDeadline, tokenSessionId } from '@/api/session'
// Run only through the disposable runner documented in README; never against development data.
describe('real backend authentication over HTTP via Vite proxy', () => {
  it('registers, logs in, verifies profile, rejects bad credentials and duplicate registration, then logs out', async () => {
    const email = `${crypto.randomUUID()}@securepay.test`
    const password = Array.from(crypto.getRandomValues(new Uint8Array(24)), (n) =>
      n.toString(16).padStart(2, '0'),
    ).join('')
    const input = { firstName: 'Frontend', lastName: 'Smoke', email, password }
    const registered = await authApi.register(input)
    expect(registered.role).toBe('CUSTOMER')
    expect(registered.status).toBe('ACTIVE')
    expect(Object.keys(registered).sort()).toEqual(
      ['id', 'firstName', 'lastName', 'email', 'role', 'status', 'createdAt'].sort(),
    )
    // Boolean checks avoid logging credential-containing Axios errors on failure.
    let duplicate = 0
    try {
      await authApi.register(input)
    } catch (e) {
      if (typeof e === 'object' && e !== null && 'status' in e) duplicate = Number(e.status)
    }
    expect(duplicate).toBe(409)
    let invalid = 0
    try {
      await authApi.login({
        email,
        password: Array.from(crypto.getRandomValues(new Uint8Array(24)), (n) =>
          n.toString(16).padStart(2, '0'),
        ).join(''),
      })
    } catch (e) {
      if (typeof e === 'object' && e !== null && 'status' in e) invalid = Number(e.status)
    }
    expect(invalid).toBe(401)
    const result = await authApi.login({ email, password })
    expect(tokenDeadline(result.accessToken, result.expiresIn) > Date.now()).toBe(true)
    let token: string | null = result.accessToken
    const cleanup = bindSession(
      () => token,
      () => {
        token = null
      },
    )
    try {
      const profile = await authApi.profile()
      expect(profile.id).toBe(registered.id)
      expect(profile.email).toBe(email)
      const admin = await apiClient.get('/admin/payments/550e8400-e29b-41d4-a716-446655440000', {
        validateStatus: () => true,
      })
      expect(admin.status).toBe(403)
      token = 'invalid-jwt'
      let unauthorized = 0
      try {
        await authApi.profile()
      } catch (e) {
        if (typeof e === 'object' && e !== null && 'status' in e) unauthorized = Number(e.status)
      }
      expect(unauthorized).toBe(401)
      expect(token === null).toBe(true)
      token = null
      await expect(authApi.profile()).rejects.toThrow('Session unavailable')
    } finally {
      cleanup()
    }
  })
  it('rotates a cookie-backed session and revokes both access tokens on logout', async () => {
    const email = `${crypto.randomUUID()}@securepay.test`,
      password = `Isolated-${crypto.randomUUID()}!`
    await authApi.register({ firstName: 'Session', lastName: 'Test', email, password })
    const first = await authApi.login({ email, password })
    const sid = tokenSessionId(first.accessToken)
    const next = await authApi.refresh(sid)
    expect(tokenSessionId(next.accessToken)).toBe(sid)
    expect(first.accessToken === next.accessToken).toBe(false)
    let token: string | null = first.accessToken
    const cleanup = bindSession(
      () => token,
      () => {
        token = null
      },
    )
    try {
      expect((await authApi.profile()).id).toBe(first.user.id)
      await authApi.logout(sid)
      token = next.accessToken
      let status = 0
      try {
        await authApi.profile()
      } catch (error) {
        if (typeof error === 'object' && error && 'status' in error) status = Number(error.status)
      }
      expect(status).toBe(401)
    } finally {
      cleanup()
    }
  })
})
