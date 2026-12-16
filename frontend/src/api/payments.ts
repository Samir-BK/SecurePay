import { parse } from 'lossless-json'
import { apiClient } from '@/api/client'
import { accountIdSchema } from '@/schemas/account'
import { paginationSchema, readPage } from '@/schemas/page'
import {
  paymentTextResponse as textResponse,
  readPaymentResponse as read,
  readSubmission,
  locationPaymentId,
} from '@/api/payment-transport'
import { paymentSchema } from '@/schemas/payment'
import type { Payment } from '@/schemas/payment'
import type { TransferPayload } from '@/schemas/transfer'
import { transferSchema } from '@/schemas/transfer'
import { decimalMoney, parseBalance } from '@/utils/money'
export function matchPayment(payment: Payment, payload: TransferPayload) {
  if (
    payment.type !== 'TRANSFER' ||
    payment.sourceAccountId?.toLowerCase() !== payload.sourceAccountId ||
    payment.destinationAccountId.toLowerCase() !== payload.destinationAccountId ||
    payment.amount !== parseBalance(payload.amount)
  )
    throw new Error('Payment does not match the confirmed intent')
  return payment
}
export function paymentLocation(error: unknown) {
  return locationPaymentId(error, '/api/payments')
}
export const paymentsApi = {
  list: async (page: number, size: number, signal?: AbortSignal) => {
    paginationSchema.parse({ page, size })
    const response = await apiClient.get('/payments', {
      ...textResponse,
      params: { page, size },
      ...(signal ? { signal } : {}),
    })
    if (typeof response.data !== 'string') throw new Error('Invalid payment history response')
    return readPage(paymentSchema, parse(response.data), page, size)
  },
  transfer: async (payload: TransferPayload, key: string) => {
    const valid = transferSchema.parse(payload)
    if (!/^[0-9a-f-]{36}$/i.test(key)) throw new Error('Invalid transfer key')
    // Construct a numeric JSON literal directly from validated exact cents, never Number().
    const body = `{"sourceAccountId":${JSON.stringify(valid.sourceAccountId)},"destinationAccountId":${JSON.stringify(valid.destinationAccountId)},"amount":${decimalMoney(parseBalance(valid.amount))}}`
    const response = await apiClient.post('/payments/transfers', body, {
      ...textResponse,
      headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
    })
    const result = readSubmission(response)
    return { payment: matchPayment(result.payment, payload), replayed: result.replayed }
  },
  get: async (id: string, signal?: AbortSignal) => {
    const response = await apiClient.get(`/payments/${accountIdSchema.parse(id)}`, {
      ...textResponse,
      ...(signal ? { signal } : {}),
    })
    const payment = read(response.data)
    if (payment.id.toLowerCase() !== id.toLowerCase()) throw new Error('Payment identity mismatch')
    return payment
  },
}
