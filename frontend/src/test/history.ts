import { account } from '@/test/accounts'
import { payment } from '@/test/payments'
import type { HistoryPage } from '@/schemas/page'
import type { Transaction } from '@/schemas/transaction'
export function historyPage<T>(
  content: T[] = [],
  page = 0,
  size = 20,
  total = BigInt(content.length),
): HistoryPage<T> {
  return {
    content,
    page,
    size,
    totalElements: total,
    totalPages: Number((total + BigInt(size) - 1n) / BigInt(size)),
  }
}
export const transaction: Transaction = {
  id: '550e8400-e29b-41d4-a716-446655440004',
  paymentId: payment.id,
  accountId: account.id,
  type: 'TRANSFER',
  side: 'DEBIT',
  amount: 1234n,
  currency: 'EUR',
  createdAt: payment.createdAt,
}
export function transactionJson(amount = '12.34') {
  return JSON.stringify({ ...transaction, amount: null }).replace(
    '"amount":null',
    `"amount":${amount}`,
  )
}
export function pageJson(content: string[], page = 0, size = 20, total = content.length) {
  return `{"content":[${content.join(',')}],"page":${page},"size":${size},"totalElements":${total},"totalPages":${Math.ceil(total / size)}}`
}
