import { useEffect, useRef, useState } from 'react'
import type { PropsWithChildren } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { matchPayment, paymentLocation, paymentsApi } from '@/api/payments'
import { TransferContext } from '@/context/transfer-context'
import type { TransferIntent } from '@/context/transfer-context'
import type { TransferPayload } from '@/schemas/transfer'
import type { Payment } from '@/schemas/payment'
import { useAuth } from '@/hooks/useAuth'
import { accountKeys } from '@/hooks/useAccounts'
import { transferError } from '@/utils/transfer-errors'
const marker = 'securepay.transfer.unresolved'
const terminal = (intent: TransferIntent) =>
  intent.phase === 'completed' || intent.phase === 'rejected'
export function TransferProvider({ children }: PropsWithChildren) {
  const { user } = useAuth()
  const cache = useQueryClient()
  const [records, setRecords] = useState<Record<string, TransferIntent>>({})
  const current = useRef(records)
  const activeUser = useRef(user)
  const locks = useRef(new Set<string>())
  const [working, setWorking] = useState(false)
  const [lostRecovery] = useState(() => {
    try {
      return sessionStorage.getItem(marker) === '1'
    } catch {
      return false
    }
  })
  useEffect(() => {
    activeUser.current = user
  }, [user])
  const mutation = useMutation({
    mutationFn: ({ payload, key }: TransferIntent) => paymentsApi.transfer(payload, key),
    retry: false,
  })
  const save = (intent: TransferIntent) => {
    current.current = { ...current.current, [intent.owner]: intent }
    setRecords(current.current)
    try {
      if (Object.values(current.current).some((i) => !terminal(i)))
        sessionStorage.setItem(marker, '1')
      else sessionStorage.removeItem(marker)
    } catch {
      /* Storage is optional; the visible warning still applies. */
    }
  }
  const unresolved = Object.values(records).some((i) => !terminal(i))
  useEffect(() => {
    if (!unresolved) return
    const warn = (event: BeforeUnloadEvent) => {
      event.preventDefault()
      event.returnValue = ''
    }
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [unresolved])
  const refresh = async (owner: string) => {
    if (activeUser.current?.id === owner)
      await cache.invalidateQueries({ queryKey: accountKeys.all(owner) })
  }
  const accept = (intent: TransferIntent, payment: Payment, replayed?: boolean) => {
    matchPayment(payment, intent.payload)
    if (intent.paymentId && intent.paymentId !== payment.id)
      throw new Error('Payment identity changed')
    const next: TransferIntent = {
      ...intent,
      payment,
      paymentId: payment.id,
      phase:
        payment.status === 'COMPLETED'
          ? 'completed'
          : payment.status === 'REJECTED'
            ? 'rejected'
            : 'pending',
      ...(replayed !== undefined ? { replayed } : {}),
    }
    save(next)
    return next
  }
  const lookup = async (intent: TransferIntent) => {
    if (!intent.paymentId) return intent
    const payment = await cache.fetchQuery({
      queryKey: ['payment', intent.owner, intent.paymentId],
      queryFn: ({ signal }) => paymentsApi.get(intent.paymentId ?? '', signal),
      retry: false,
      staleTime: 0,
    })
    return accept(intent, payment)
  }
  const post = async (intent: TransferIntent) => {
    save({ ...intent, phase: 'submitting' })
    try {
      const result = await mutation.mutateAsync(intent)
      accept(intent, result.payment, result.replayed)
    } catch (error) {
      const paymentId = intent.paymentId ?? paymentLocation(error)
      save({ ...intent, ...transferError(error), ...(paymentId ? { paymentId } : {}) })
    }
  }
  const run = async (intent: TransferIntent, operation: () => Promise<void>) => {
    const saved = current.current[intent.owner]
    if (locks.current.has(intent.key) || (saved && terminal(saved))) return
    locks.current.add(intent.key)
    setWorking(true)
    try {
      await operation()
    } catch (error) {
      save({ ...(current.current[intent.owner] ?? intent), ...transferError(error) })
    } finally {
      locks.current.delete(intent.key)
      setWorking(locks.current.size > 0)
      await refresh(intent.owner)
    }
  }
  const intent = user ? (records[user.id] ?? null) : null
  const blockedByRecovery = !intent && (lostRecovery || unresolved)
  const confirm = async (payload: TransferPayload) => {
    if (
      !user ||
      activeUser.current !== user ||
      user.role !== 'CUSTOMER' ||
      blockedByRecovery ||
      current.current[user.id]
    )
      return
    const next: TransferIntent = {
      key: crypto.randomUUID(),
      owner: user.id,
      payload: Object.freeze({ ...payload }),
      phase: 'submitting',
    }
    save(next)
    await run(next, () => post(next))
  }
  const check = async () => {
    if (!intent || activeUser.current?.id !== intent.owner || !intent.paymentId || terminal(intent))
      return
    await run(intent, async () => {
      await lookup(intent)
    })
  }
  const retry = async () => {
    if (
      !intent ||
      activeUser.current?.id !== intent.owner ||
      !['uncertain', 'pending'].includes(intent.phase)
    )
      return
    await run(intent, async () => {
      const latest = await lookup(intent)
      if (!terminal(latest)) await post(latest)
    })
  }
  const startNew = () => {
    if (!user || !intent || !terminal(intent) || locks.current.has(intent.key)) return
    const next = { ...current.current }
    delete next[user.id]
    current.current = next
    setRecords(next)
  }
  return (
    <TransferContext.Provider
      value={{ intent, blockedByRecovery, working, confirm, retry, check, startNew }}
    >
      {children}
    </TransferContext.Provider>
  )
}
