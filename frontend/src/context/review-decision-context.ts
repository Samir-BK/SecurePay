import { createContext } from 'react'
import type { DecisionAction, ReviewDecision } from '@/schemas/fraud-review'
export interface ReviewIntent {
  reviewId: string
  paymentId: string
  action: DecisionAction
  justification: string
  phase: 'submitting' | 'uncertain' | 'conflict' | 'settled' | 'denied'
  result?: ReviewDecision
}
export interface ReviewDecisionState {
  get: (id: string) => ReviewIntent | undefined
  lost: (id: string) => boolean
  confirm: (intent: Omit<ReviewIntent, 'phase' | 'result'>) => Promise<void>
  retry: (id: string) => Promise<void>
}
export const ReviewDecisionContext = createContext<ReviewDecisionState | null>(null)
