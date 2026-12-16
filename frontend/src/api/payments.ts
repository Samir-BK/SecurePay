import axios from 'axios'
import { parse } from 'lossless-json'
import { apiClient } from '@/api/client'
import { accountIdSchema } from '@/schemas/account'
import { paymentSchema } from '@/schemas/payment'
import type { Payment } from '@/schemas/payment'
import type { TransferPayload } from '@/schemas/transfer'
import { transferSchema } from '@/schemas/transfer'
import { decimalMoney, parseBalance } from '@/utils/money'
const textResponse = { responseType: 'text' as const, transformResponse: [(data: unknown) => data] }
function read(data: unknown): Payment {
  if (typeof data !== 'string') throw new Error('Invalid payment response')
  return paymentSchema.parse(parse(data))
}
export function matchPayment(payment: Payment, payload: TransferPayload) {
  if (
    payment.sourceAccountId.toLowerCase() !== payload.sourceAccountId ||
    payment.destinationAccountId.toLowerCase() !== payload.destinationAccountId ||
    payment.amount !== parseBalance(payload.amount)
  )
    throw new Error('Payment does not match the confirmed intent')
  return payment
}
export function paymentLocation(error: unknown): string | undefined {
  if (!axios.isAxiosError(error)) return undefined
  const raw: unknown = error.response?.headers['location']
  if (typeof raw !== 'string') return undefined
  try {
    const url = new URL(raw, 'https://local.invalid')
    const match = /^\/api\/payments\/([^/]+)$/.exec(url.pathname)
    return !url.search && !url.hash && match && accountIdSchema.safeParse(match[1]).success
      ? match[1]
      : undefined
  } catch {
    return undefined
  }
}
export const paymentsApi = {
  transfer: async (payload: TransferPayload, key: string) => {
    const valid = transferSchema.parse(payload)
    if (!/^[0-9a-f-]{36}$/i.test(key)) throw new Error('Invalid transfer key')
    // Construct a numeric JSON literal directly from validated exact cents, never Number().
    const body = `{"sourceAccountId":${JSON.stringify(valid.sourceAccountId)},"destinationAccountId":${JSON.stringify(valid.destinationAccountId)},"amount":${decimalMoney(parseBalance(valid.amount))}}`
    const response = await apiClient.post('/payments/transfers', body, {
      ...textResponse,
      headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
    })
    if (![200, 201].includes(response.status)) throw new Error('Unexpected transfer response')
    const replay: unknown = response.headers['idempotent-replay']
    if (replay !== (response.status === 200 ? 'true' : 'false'))
      throw new Error('Invalid payment replay metadata')
    return { payment: matchPayment(read(response.data), payload), replayed: replay === 'true' }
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
