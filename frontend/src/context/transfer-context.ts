import { createContext } from 'react'
import type { TransferPayload } from '@/schemas/transfer'
import type { PaymentIntent, PaymentIntentState } from '@/types/payment-intent'
export type TransferIntent = PaymentIntent<TransferPayload>
export type TransferState = PaymentIntentState<TransferPayload>
export const TransferContext = createContext<TransferState | null>(null)
