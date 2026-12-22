import { useContext } from 'react'
import { ReviewDecisionContext } from '@/context/review-decision-context'
export function useReviewDecision() {
  const value = useContext(ReviewDecisionContext)
  if (!value) throw new Error('Review decision provider required')
  return value
}
