import type { PropsWithChildren } from 'react'
import { FundingContext } from '@/context/funding-context'
import { usePaymentIntent } from '@/hooks/usePaymentIntent'
import { adminApi, matchFunding, fundingLocation } from '@/api/admin'
import { adminKeys } from '@/config/admin-keys'
import type { FundingPayload } from '@/schemas/funding'
import type { PaymentIntentOptions } from '@/types/payment-intent'
import { fundingError } from '@/utils/funding-errors'
const options: PaymentIntentOptions<FundingPayload> = {
  role: 'ADMIN',
  marker: 'securepay.funding.unresolved',
  submit: adminApi.fund,
  read: adminApi.get,
  match: matchFunding,
  location: fundingLocation,
  detailKey: adminKeys.payment,
  error: fundingError,
  invalidate: (cache, owner) => cache.invalidateQueries({ queryKey: adminKeys.payments(owner) }),
}
export function FundingProvider({ children }: PropsWithChildren) {
  const state = usePaymentIntent(options)
  return <FundingContext.Provider value={state}>{children}</FundingContext.Provider>
}
