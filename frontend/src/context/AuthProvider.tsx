import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { PropsWithChildren } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { AuthContext } from '@/context/auth-context'
import type { LoginRequest, User } from '@/schemas/auth'
import type { authResponseSchema } from '@/schemas/auth'
import type { z } from 'zod'

type AuthResponse = z.infer<typeof authResponseSchema>
const logoutMarker = 'securepay.auth.logoutPending'
function pendingLogout() {
  try {
    return sessionStorage.getItem(logoutMarker) === '1'
  } catch {
    return false
  }
}
function markLogout(pending: boolean) {
  try {
    if (pending) sessionStorage.setItem(logoutMarker, '1')
    else sessionStorage.removeItem(logoutMarker)
  } catch {
    /* Memory still fails closed. */
  }
}
export function AuthProvider({ children }: PropsWithChildren) {
  const cache = useQueryClient()
  const session = useRef<{ token: string; deadline: number; id: string } | null>(null)
  const generation = useRef(0)
  const active = useRef<User | null>(null)
  const mounted = useRef(true)
  const cleanup = useRef<(() => void) | null>(null)
  const renewing = useRef<Promise<void> | null>(null)
  const renewRef = useRef<() => Promise<void>>(() =>
    Promise.reject(new Error('Session unavailable')),
  )
  const channel = useRef<BroadcastChannel | null>(null)
  const [user, setUser] = useState<User | null>(null)
  const [busy, setBusy] = useState(true)
  const [expired, setExpired] = useState(false)
  const [sessionIssue, setSessionIssue] = useState('')
  const clear = useCallback(
    (expiry = false) => {
      generation.current++
      session.current = null
      active.current = null
      setUser(null)
      setBusy(false)
      setExpired(expiry)
      void cache.cancelQueries()
      cache.clear()
    },
    [cache],
  )
  const establish = useCallback(
    async (
      result: AuthResponse,
      attempt: number,
      verifyProfile: boolean,
      expected?: { id: string; user: User },
    ) => {
      const { bindSession, tokenDeadline, tokenSessionId } = await import('@/api/session')
      if (!mounted.current || attempt !== generation.current) return
      const id = tokenSessionId(result.accessToken)
      if (
        result.user.status !== 'ACTIVE' ||
        (expected &&
          (id !== expected.id ||
            result.user.id !== expected.user.id ||
            result.user.role !== expected.user.role))
      )
        throw new Error('Session changed')
      session.current = {
        token: result.accessToken,
        deadline: tokenDeadline(result.accessToken, result.expiresIn),
        id,
      }
      if (!cleanup.current)
        cleanup.current = bindSession(
          () => session.current?.token ?? null,
          (token) => {
            if (active.current && session.current?.token === token) clear(true)
          },
          () => generation.current,
          () =>
            active.current ? renewRef.current() : Promise.reject(new Error('Session unavailable')),
        )
      let profile = result.user
      if (verifyProfile) {
        const { authApi } = await import('@/api/auth')
        profile = await authApi.profile()
        if (
          profile.id !== result.user.id ||
          profile.status !== 'ACTIVE' ||
          profile.role !== result.user.role
        )
          throw new Error('Invalid profile')
      }
      if (!mounted.current || attempt !== generation.current) return
      // Renewal keeps the same actor object: financial/review in-flight fences remain valid.
      const retained = expected ? expected.user : profile
      active.current = retained
      setUser(retained)
      setExpired(false)
      setSessionIssue('')
    },
    [clear],
  )
  const renew = useCallback((): Promise<void> => {
    if (renewing.current) return renewing.current
    const current = session.current,
      owner = active.current,
      attempt = generation.current
    if (!current || !owner) return Promise.reject(new Error('Session unavailable'))
    const work = (async () => {
      try {
        const { authApi } = await import('@/api/auth')
        if (attempt !== generation.current) throw new Error('Session changed')
        const result = await authApi.refresh(current.id)
        await establish(result, attempt, false, { id: current.id, user: owner })
        if (attempt !== generation.current) throw new Error('Session changed')
      } catch (error) {
        if (mounted.current && attempt === generation.current) {
          clear(true)
          setSessionIssue(
            'Session renewal could not be confirmed. Sign in again; keep any original payment recovery details.',
          )
        }
        throw error
      }
    })()
    renewing.current = work
    void work
      .finally(() => {
        if (renewing.current === work) renewing.current = null
      })
      .catch(() => undefined)
    return work
  }, [clear, establish])
  useLayoutEffect(() => {
    renewRef.current = renew
  }, [renew])
  useEffect(() => {
    mounted.current = true
    const attempt = generation.current
    const restore = async () => {
      try {
        const { authApi } = await import('@/api/auth')
        if (attempt !== generation.current) return
        if (pendingLogout()) {
          await authApi.logout()
          markLogout(false)
        } else await establish(await authApi.refresh(), attempt, false)
      } catch (error) {
        if (mounted.current && attempt === generation.current) {
          clear(false)
          const status = (error as { response?: { status?: number } } | null)?.response?.status
          if (pendingLogout() || status !== 401)
            setSessionIssue(
              'Session restoration is unavailable. Sign in explicitly; do not replace an uncertain payment.',
            )
        }
      } finally {
        if (mounted.current && attempt === generation.current) setBusy(false)
      }
    }
    void restore()
    if (typeof BroadcastChannel !== 'undefined') {
      channel.current = new BroadcastChannel('securepay-auth')
      channel.current.onmessage = () => clear(true)
    }
    return () => {
      mounted.current = false
      generation.current = attempt + 1
      active.current = null
      session.current = null
      cleanup.current?.()
      cleanup.current = null
      channel.current?.close()
      channel.current = null
    }
  }, [clear, establish])
  useEffect(() => {
    if (!user) return
    const check = () => {
      if (session.current && session.current.deadline - Date.now() <= 30_000)
        void renewRef.current().catch(() => undefined)
    }
    const timer = window.setInterval(check, 1000)
    window.addEventListener('focus', check)
    document.addEventListener('visibilitychange', check)
    return () => {
      window.clearInterval(timer)
      window.removeEventListener('focus', check)
      document.removeEventListener('visibilitychange', check)
    }
  }, [user])
  const login = async (input: LoginRequest) => {
    clear()
    const attempt = generation.current
    setBusy(true)
    setSessionIssue('')
    try {
      const { authApi } = await import('@/api/auth')
      if (attempt !== generation.current) return
      await establish(await authApi.login(input), attempt, true)
      if (attempt === generation.current) {
        markLogout(false)
        channel.current?.postMessage({ type: 'changed' })
      }
    } catch (error) {
      if (mounted.current && attempt === generation.current) {
        clear()
        throw error
      }
    } finally {
      if (mounted.current && attempt === generation.current) setBusy(false)
    }
  }
  const logout = () => {
    const id = session.current?.id
    markLogout(true)
    clear()
    const attempt = generation.current
    channel.current?.postMessage({ type: 'changed' })
    void (async () => {
      try {
        const { authApi } = await import('@/api/auth')
        await authApi.logout(id)
        if (attempt === generation.current) {
          markLogout(false)
          setSessionIssue('')
        }
      } catch {
        if (mounted.current && attempt === generation.current)
          setSessionIssue(
            'Server sign-out could not be confirmed. Session restoration is blocked until sign-out succeeds or you sign in again.',
          )
      }
    })()
  }
  return (
    <AuthContext.Provider value={{ user, busy, expired, sessionIssue, login, logout }}>
      {children}
    </AuthContext.Provider>
  )
}
