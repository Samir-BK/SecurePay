import { useLayoutEffect, useRef, useState } from 'react'
import type { PropsWithChildren } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import { ReviewDecisionContext } from '@/context/review-decision-context'
import type { ReviewIntent } from '@/context/review-decision-context'
import { reviewKeys } from '@/config/review-keys'
import { adminKeys } from '@/config/admin-keys'
const marker = (owner: string, id: string) => `securepay.review.unresolved.${owner}.${id}`
export function ReviewDecisionProvider({ children }: PropsWithChildren) {
  const { user } = useAuth()
  const active = useRef(user)
  useLayoutEffect(() => {
    active.current = user
  }, [user])
  const cache = useQueryClient()
  const current = useRef<Record<string, ReviewIntent>>({})
  const [records, setRecords] = useState<Record<string, ReviewIntent>>({})
  const locks = useRef(new Set<string>())
  const save = (owner: string, intent: ReviewIntent) => {
    current.current = { ...current.current, [`${owner}:${intent.reviewId}`]: intent }
    setRecords(current.current)
    try {
      if (intent.phase === 'settled') sessionStorage.removeItem(marker(owner, intent.reviewId))
      else sessionStorage.setItem(marker(owner, intent.reviewId), '1')
    } catch {
      /* In-memory safety remains; storage is optional. */
    }
  }
  const lost = (id: string) => {
    try {
      return (
        !!user &&
        !records[`${user.id}:${id}`] &&
        sessionStorage.getItem(marker(user.id, id)) === '1'
      )
    } catch {
      return false
    }
  }
  const run = async (owner: NonNullable<typeof user>, intent: ReviewIntent) => {
    const key = `${owner.id}:${intent.reviewId}`
    if (active.current !== owner || owner.role !== 'ADMIN' || locks.current.has(key)) return
    locks.current.add(key)
    save(owner.id, { ...intent, phase: 'submitting' })
    try {
      const { fraudReviewsApi } = await import('@/api/fraud-reviews')
      if (active.current !== owner) throw new Error('Session changed')
      const result = await fraudReviewsApi.decide(
        intent.reviewId,
        intent.paymentId,
        intent.action,
        intent.justification,
      )
      save(owner.id, { ...intent, phase: 'settled', result })
    } catch (error) {
      let status: number | undefined
      try {
        const { isAxiosError } = await import('axios')
        if (isAxiosError(error)) status = error.response?.status
      } catch {
        /* A missing dependency chunk is also an uncertain outcome. */
      }
      save(owner.id, {
        ...intent,
        phase:
          status === 409
            ? 'conflict'
            : status === 403 || status === 404 || status === 400
              ? 'denied'
              : 'uncertain',
      })
    } finally {
      locks.current.delete(key)
      if (active.current === owner) {
        await Promise.all([
          cache.invalidateQueries({ queryKey: reviewKeys.root(owner.id) }),
          cache.invalidateQueries({ queryKey: adminKeys.payments(owner.id) }),
        ])
      }
    }
  }
  const get = (id: string) => (user?.role === 'ADMIN' ? records[`${user.id}:${id}`] : undefined)
  return (
    <ReviewDecisionContext.Provider
      value={{
        get,
        lost,
        confirm: async (intent) => {
          if (
            !user ||
            user.role !== 'ADMIN' ||
            active.current !== user ||
            lost(intent.reviewId) ||
            current.current[`${user.id}:${intent.reviewId}`]
          )
            return
          await run(user, { ...intent, phase: 'submitting' })
        },
        retry: async (id) => {
          const intent = get(id)
          if (user && intent && intent.phase === 'uncertain') await run(user, intent)
        },
      }}
    >
      {children}
    </ReviewDecisionContext.Provider>
  )
}
