import { createContext } from 'react'
import type { FundingPayload } from '@/schemas/funding'
import type { PaymentIntentState } from '@/types/payment-intent'
export const FundingContext = createContext<PaymentIntentState<FundingPayload> | null>(null)
