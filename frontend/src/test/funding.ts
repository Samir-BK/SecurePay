import type { FundingPayload } from '@/schemas/funding'
import type { Payment } from '@/schemas/payment'
import { payment } from '@/test/payments'
export const fundingPayload: FundingPayload = {
  destinationAccountId: payment.destinationAccountId,
  amount: '12.34',
}
export const fundingPayment: Payment = {
  ...payment,
  type: 'SIMULATED_FUNDING',
  sourceAccountId: null,
}
export function fundingJson(amount = '12.34') {
  return JSON.stringify({ ...fundingPayment, amount: null }).replace(
    '"amount":null',
    `"amount":${amount}`,
  )
}
