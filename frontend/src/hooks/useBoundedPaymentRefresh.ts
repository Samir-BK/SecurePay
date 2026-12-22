import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useAuth } from '@/hooks/useAuth'
export const PAYMENT_REFRESH_INTERVAL = 5000
export const PAYMENT_REFRESH_LIMIT = 12
/** Read-only, view/actor-scoped budget. No callback here may submit a financial POST. */
export function useBoundedPaymentRefresh(
  resource: string,
  waiting: boolean,
  fetching: boolean,
  failed: boolean,
  refresh: () => Promise<unknown>,
) {
  const { user } = useAuth()
  const key = `${user?.id ?? ''}:${resource}`
  const [budget, setBudget] = useState({ key, attempts: 0 })
  if (budget.key !== key) setBudget({ key, attempts: 0 })
  const attempts = budget.key === key ? budget.attempts : 0
  const active = useRef(user)
  useLayoutEffect(() => {
    active.current = user
  }, [user])
  useEffect(() => {
    if (
      user?.role !== 'CUSTOMER' ||
      !waiting ||
      fetching ||
      failed ||
      attempts >= PAYMENT_REFRESH_LIMIT
    )
      return
    const timer = window.setTimeout(() => {
      if (active.current !== user) return
      setBudget((v) => (v.key === key ? { key, attempts: v.attempts + 1 } : v))
      void refresh().catch(() => {
        if (active.current !== user) return
        setBudget((v) => (v.key === key ? { key, attempts: PAYMENT_REFRESH_LIMIT } : v))
      })
    }, PAYMENT_REFRESH_INTERVAL)
    return () => window.clearTimeout(timer)
  }, [user, key, waiting, fetching, failed, attempts, refresh])
  return { attempts, paused: waiting && (failed || attempts >= PAYMENT_REFRESH_LIMIT) }
}
