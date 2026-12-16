import type { Payment } from '@/schemas/payment'
import type { TransferPayload } from '@/schemas/transfer'
import { account } from '@/test/accounts'
export const payload: TransferPayload = {
  sourceAccountId: account.id,
  destinationAccountId: '550e8400-e29b-41d4-a716-446655440002',
  amount: '12.34',
}
export const payment: Payment = {
  id: '550e8400-e29b-41d4-a716-446655440003',
  type: 'TRANSFER',
  sourceAccountId: payload.sourceAccountId,
  destinationAccountId: payload.destinationAccountId,
  amount: 1234n,
  currency: 'EUR',
  status: 'COMPLETED',
  failureCode: null,
  createdAt: '2026-01-01T10:00:00Z',
  completedAt: '2026-01-01T10:00:01Z',
}
export function paymentJson(amount = '12.34', patch: Partial<Omit<Payment, 'amount'>> = {}) {
  return JSON.stringify({ ...payment, ...patch, amount: null }).replace(
    '"amount":null',
    `"amount":${amount}`,
  )
}
