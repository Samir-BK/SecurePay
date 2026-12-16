import type { QueryClient, QueryKey } from '@tanstack/react-query'
import type { Payment } from '@/schemas/payment'
export interface PaymentIntent<P> {
  readonly key: string
  readonly owner: string
  readonly payload: P
  phase: 'submitting' | 'pending' | 'completed' | 'rejected' | 'uncertain' | 'conflict' | 'blocked'
  payment?: Payment
  paymentId?: string
  replayed?: boolean
  message?: string
}
export interface PaymentIntentState<P> {
  intent: PaymentIntent<P> | null
  blockedByRecovery: boolean
  working: boolean
  confirm: (payload: P) => Promise<void>
  retry: () => Promise<void>
  check: () => Promise<void>
  startNew: () => void
}
export interface PaymentIntentOptions<P> {
  role: 'CUSTOMER' | 'ADMIN'
  marker: string
  submit: (payload: P, key: string) => Promise<{ payment: Payment; replayed: boolean }>
  read: (id: string, signal?: AbortSignal) => Promise<Payment>
  match: (payment: Payment, payload: P) => Payment
  location: (error: unknown) => string | undefined
  detailKey: (owner: string, id: string) => QueryKey
  invalidate: (cache: QueryClient, owner: string) => Promise<unknown>
  error: (error: unknown) => { phase: 'uncertain' | 'conflict' | 'blocked'; message: string }
}
