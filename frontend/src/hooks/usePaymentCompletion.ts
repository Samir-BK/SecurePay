import { useEffect, useRef } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import { accountKeys } from '@/hooks/useAccounts'
import { historyKeys } from '@/config/history-keys'
import type { Payment } from '@/schemas/payment'
import type { User } from '@/schemas/auth'
/** Observing history refreshes financial reads; it never resolves an original uncertain intent. */
export function usePaymentCompletion(payments: readonly Payment[] | undefined) {
  const { user } = useAuth()
  const cache = useQueryClient()
  const seen = useRef<{ user: User | null; ids: Set<string> }>({ user: null, ids: new Set() })
  useEffect(() => {
    if (seen.current.user !== user) seen.current = { user, ids: new Set() }
    if (user?.role !== 'CUSTOMER' || !payments) return
    const completed = payments.filter(
      (p) => p.status === 'COMPLETED' && !seen.current.ids.has(p.id),
    )
    if (!completed.length) return
    for (const p of completed) seen.current.ids.add(p.id)
    void cache.invalidateQueries({ queryKey: accountKeys.all(user.id) })
    void cache.invalidateQueries({ queryKey: historyKeys.transactions(user.id) })
  }, [user, payments, cache])
}
