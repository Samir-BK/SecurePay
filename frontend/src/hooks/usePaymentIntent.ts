import { useEffect, useRef, useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import type { Payment } from '@/schemas/payment'
import type {
  PaymentIntent,
  PaymentIntentOptions,
  PaymentIntentState,
} from '@/types/payment-intent'
const terminal = <P>(intent: PaymentIntent<P>) =>
  intent.phase === 'completed' || intent.phase === 'rejected'
export function usePaymentIntent<P extends object>(
  options: PaymentIntentOptions<P>,
): PaymentIntentState<P> {
  const marker = options.marker
  const { user } = useAuth()
  const cache = useQueryClient()
  const [records, setRecords] = useState<Record<string, PaymentIntent<P>>>({})
  const current = useRef(records)
  const activeUser = useRef(user)
  const locks = useRef(new Set<string>())
  const [workingKey, setWorkingKey] = useState<string | null>(null)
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
  const requireActor = (owner: string) => {
    if (activeUser.current?.id !== owner || activeUser.current.role !== options.role)
      throw new Error('Payment actor changed')
  }
  const mutation = useMutation({
    mutationFn: ({ payload, key, owner }: PaymentIntent<P>) => {
      requireActor(owner)
      return options.submit(payload, key)
    },
    retry: false,
  })
  const save = (intent: PaymentIntent<P>) => {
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
    if (activeUser.current?.id === owner && activeUser.current.role === options.role)
      await options.invalidate(cache, owner)
  }
  const accept = (intent: PaymentIntent<P>, payment: Payment, replayed?: boolean) => {
    options.match(payment, intent.payload)
    if (intent.paymentId && intent.paymentId !== payment.id)
      throw new Error('Payment identity changed')
    const next: PaymentIntent<P> = {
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
  const lookup = async (intent: PaymentIntent<P>) => {
    if (!intent.paymentId) return intent
    const payment = await cache.fetchQuery({
      queryKey: options.detailKey(intent.owner, intent.paymentId),
      queryFn: ({ signal }) => {
        requireActor(intent.owner)
        return options.read(intent.paymentId ?? '', signal)
      },
      retry: false,
      staleTime: 0,
    })
    return accept(intent, payment)
  }
  const post = async (intent: PaymentIntent<P>) => {
    save({ ...intent, phase: 'submitting' })
    try {
      const result = await mutation.mutateAsync(intent)
      accept(intent, result.payment, result.replayed)
    } catch (error) {
      const paymentId = intent.paymentId ?? options.location(error)
      save({ ...intent, ...options.error(error), ...(paymentId ? { paymentId } : {}) })
    }
  }
  const run = async (intent: PaymentIntent<P>, operation: () => Promise<void>) => {
    const saved = current.current[intent.owner]
    if (locks.current.has(intent.key) || (saved && terminal(saved))) return
    locks.current.add(intent.key)
    setWorkingKey(intent.key)
    try {
      await operation()
    } catch (error) {
      save({ ...(current.current[intent.owner] ?? intent), ...options.error(error) })
    } finally {
      locks.current.delete(intent.key)
      setWorkingKey(null)
      await refresh(intent.owner)
    }
  }
  const intent = user?.role === options.role ? (records[user.id] ?? null) : null
  const blockedByRecovery = !intent && (lostRecovery || unresolved)
  const confirm = async (payload: P) => {
    if (
      !user ||
      activeUser.current !== user ||
      user.role !== options.role ||
      blockedByRecovery ||
      current.current[user.id]
    )
      return
    const next: PaymentIntent<P> = {
      key: crypto.randomUUID(),
      owner: user.id,
      payload: Object.freeze({ ...payload }),
      phase: 'submitting',
    }
    save(next)
    await run(next, () => post(next))
  }
  const check = async () => {
    if (
      !intent ||
      activeUser.current?.id !== intent.owner ||
      activeUser.current.role !== options.role ||
      !intent.paymentId ||
      terminal(intent)
    )
      return
    await run(intent, async () => {
      await lookup(intent)
    })
  }
  const retry = async () => {
    if (
      !intent ||
      activeUser.current?.id !== intent.owner ||
      activeUser.current.role !== options.role ||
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
  return {
    intent,
    blockedByRecovery,
    working: !!intent && intent.key === workingKey,
    confirm,
    retry,
    check,
    startNew,
  }
}
