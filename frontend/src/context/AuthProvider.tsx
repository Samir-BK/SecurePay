import { useCallback, useEffect, useRef, useState } from 'react'
import type { PropsWithChildren } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { AuthContext } from '@/context/auth-context'
import type { LoginRequest, User } from '@/schemas/auth'
export function AuthProvider({ children }: PropsWithChildren) {
  const cache = useQueryClient()
  const session = useRef<{ token: string; deadline: number } | null>(null)
  const generation = useRef(0)
  const transportCleanup = useRef<(() => void) | null>(null)
  const pending = useRef<AbortController | null>(null)
  const [user, setUser] = useState<User | null>(null)
  const [busy, setBusy] = useState(false)
  const [expired, setExpired] = useState(false)
  const clear = useCallback(
    (expiry = false) => {
      generation.current++
      pending.current?.abort()
      pending.current = null
      session.current = null
      setUser(null)
      setBusy(false)
      setExpired(expiry)
      void cache.cancelQueries()
      cache.clear()
    },
    [cache],
  )
  useEffect(
    () => () => {
      transportCleanup.current?.()
      transportCleanup.current = null
      clear()
    },
    [clear],
  )
  useEffect(() => {
    if (!user) return
    const check = () => {
      if (session.current && session.current.deadline <= Date.now()) clear(true)
    }
    const timer = window.setInterval(check, 1000)
    window.addEventListener('focus', check)
    document.addEventListener('visibilitychange', check)
    return () => {
      window.clearTimeout(timer)
      window.removeEventListener('focus', check)
      document.removeEventListener('visibilitychange', check)
    }
  }, [user, clear])
  const login = async (input: LoginRequest) => {
    clear()
    const attempt = generation.current
    const controller = new AbortController()
    pending.current = controller
    setBusy(true)
    try {
      const [{ authApi }, { bindSession, tokenDeadline }] = await Promise.all([
        import('@/api/auth'),
        import('@/api/session'),
      ])
      if (attempt !== generation.current) return
      if (!transportCleanup.current)
        transportCleanup.current = bindSession(
          () => {
            const current = session.current
            if (current && current.deadline <= Date.now()) {
              clear(true)
              return null
            }
            return current?.token ?? null
          },
          (token) => {
            if (session.current?.token === token) clear(true)
          },
          () => generation.current,
        )
      const result = await authApi.login(input, controller.signal)
      if (attempt !== generation.current) return
      session.current = {
        token: result.accessToken,
        deadline: tokenDeadline(result.accessToken, result.expiresIn),
      }
      const profile = await authApi.profile(controller.signal)
      if (attempt !== generation.current) return
      if (
        profile.id !== result.user.id ||
        profile.status !== 'ACTIVE' ||
        profile.role !== result.user.role
      )
        throw new Error('Invalid profile')
      setUser(profile)
      setExpired(false)
    } catch (error) {
      if (attempt === generation.current) {
        clear()
        throw error
      }
    } finally {
      if (attempt === generation.current) {
        setBusy(false)
        pending.current = null
      }
    }
  }
  return (
    <AuthContext.Provider value={{ user, busy, expired, login, logout: () => clear() }}>
      {children}
    </AuthContext.Provider>
  )
}
