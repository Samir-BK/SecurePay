import { z } from 'zod'
import { apiClient } from '@/api/client'
import { accountIdSchema } from '@/schemas/account'
import { fundingSchema } from '@/schemas/funding'
import type { FundingPayload } from '@/schemas/funding'
import type { Payment } from '@/schemas/payment'
import { decimalMoney, parseBalance } from '@/utils/money'
import {
  paymentTextResponse,
  readPaymentResponse,
  readSubmission,
  locationPaymentId,
} from '@/api/payment-transport'
const statusSchema = z.object({
  status: z.literal('UP'),
  message: z.literal('Administrator access granted'),
})
export function matchFunding(payment: Payment, payload: FundingPayload) {
  if (
    payment.type !== 'SIMULATED_FUNDING' ||
    payment.sourceAccountId !== null ||
    payment.destinationAccountId.toLowerCase() !== payload.destinationAccountId ||
    payment.amount !== parseBalance(payload.amount)
  )
    throw new Error('Payment does not match the confirmed funding intent')
  return payment
}
export function fundingLocation(error: unknown) {
  return locationPaymentId(error, '/api/admin/payments')
}
export const adminApi = {
  status: async (signal?: AbortSignal) =>
    statusSchema.parse((await apiClient.get('/admin/status', signal ? { signal } : {})).data),
  fund: async (payload: FundingPayload, key: string) => {
    const valid = fundingSchema.parse(payload)
    if (!/^[0-9a-f-]{36}$/i.test(key)) throw new Error('Invalid funding key')
    const body = `{"destinationAccountId":${JSON.stringify(valid.destinationAccountId)},"amount":${decimalMoney(parseBalance(valid.amount))}}`
    const response = await apiClient.post('/admin/payments/funding', body, {
      ...paymentTextResponse,
      headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
    })
    const result = readSubmission(response)
    return { payment: matchFunding(result.payment, payload), replayed: result.replayed }
  },
  get: async (id: string, signal?: AbortSignal) => {
    const response = await apiClient.get(`/admin/payments/${accountIdSchema.parse(id)}`, {
      ...paymentTextResponse,
      ...(signal ? { signal } : {}),
    })
    const payment = readPaymentResponse(response.data)
    if (payment.id.toLowerCase() !== id.toLowerCase()) throw new Error('Payment identity mismatch')
    return payment
  },
}
