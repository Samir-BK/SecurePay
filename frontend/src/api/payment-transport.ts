import axios from 'axios'
import type { AxiosResponse } from 'axios'
import { parse } from 'lossless-json'
import { accountIdSchema } from '@/schemas/account'
import { paymentSchema } from '@/schemas/payment'
export const paymentTextResponse = {
  responseType: 'text' as const,
  transformResponse: [(data: unknown) => data],
}
export function readPaymentResponse(data: unknown) {
  if (typeof data !== 'string') throw new Error('Invalid payment response')
  return paymentSchema.parse(parse(data))
}
export function readSubmission(response: AxiosResponse<unknown>) {
  if (![200, 201].includes(response.status)) throw new Error('Unexpected payment response')
  const replay: unknown = response.headers['idempotent-replay']
  if (replay !== (response.status === 200 ? 'true' : 'false'))
    throw new Error('Invalid payment replay metadata')
  return { payment: readPaymentResponse(response.data), replayed: replay === 'true' }
}
export function locationPaymentId(error: unknown, base: '/api/payments' | '/api/admin/payments') {
  if (!axios.isAxiosError(error)) return undefined
  const raw: unknown = error.response?.headers['location']
  if (typeof raw !== 'string') return undefined
  try {
    const url = new URL(raw, 'https://local.invalid')
    const id = url.pathname.startsWith(base + '/') ? url.pathname.slice(base.length + 1) : ''
    return !url.search && !url.hash && accountIdSchema.safeParse(id).success ? id : undefined
  } catch {
    return undefined
  }
}
