import { createContext } from 'react'
import type { Payment } from '@/schemas/payment'
import type { TransferPayload } from '@/schemas/transfer'
export interface TransferIntent {
  readonly key: string
  readonly owner: string
  readonly payload: TransferPayload
  phase: 'submitting' | 'pending' | 'completed' | 'rejected' | 'uncertain' | 'conflict' | 'blocked'
  payment?: Payment
  paymentId?: string
  replayed?: boolean
  message?: string
}
export interface TransferState {
  intent: TransferIntent | null
  blockedByRecovery: boolean
  working: boolean
  confirm: (payload: TransferPayload) => Promise<void>
  retry: () => Promise<void>
  check: () => Promise<void>
  startNew: () => void
}
export const TransferContext = createContext<TransferState | null>(null)
