import { useContext } from 'react'
import { FundingContext } from '@/context/funding-context'
export function useFunding() {
  const state = useContext(FundingContext)
  if (!state) throw new Error('FundingProvider is required')
  return state
}
