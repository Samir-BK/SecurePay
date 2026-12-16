import type { PropsWithChildren } from 'react'
import { TransferContext } from '@/context/transfer-context'
import { usePaymentIntent } from '@/hooks/usePaymentIntent'
import type { TransferPayload } from '@/schemas/transfer'
import type { PaymentIntentOptions } from '@/types/payment-intent'
import { matchPayment, paymentLocation, paymentsApi } from '@/api/payments'
import { historyKeys } from '@/config/history-keys'
import { accountKeys } from '@/hooks/useAccounts'
import { transferError } from '@/utils/transfer-errors'
const options: PaymentIntentOptions<TransferPayload> = {
  role: 'CUSTOMER',
  marker: 'securepay.transfer.unresolved',
  submit: paymentsApi.transfer,
  read: paymentsApi.get,
  match: matchPayment,
  location: paymentLocation,
  detailKey: historyKeys.payment,
  error: transferError,
  invalidate: (cache, owner) =>
    Promise.all([
      cache.invalidateQueries({ queryKey: accountKeys.all(owner) }),
      cache.invalidateQueries({ queryKey: historyKeys.payments(owner) }),
      cache.invalidateQueries({ queryKey: historyKeys.transactions(owner) }),
    ]),
}
export function TransferProvider({ children }: PropsWithChildren) {
  const state = usePaymentIntent(options)
  return <TransferContext.Provider value={state}>{children}</TransferContext.Provider>
}
