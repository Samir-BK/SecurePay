import type { Account } from '@/schemas/account'
export const account: Account = {
  id: '550e8400-e29b-41d4-a716-446655440001',
  accountNumber: '00012345678901234567',
  currency: 'EUR',
  balance: 12345n,
  status: 'ACTIVE',
  createdAt: '2026-01-01T10:00:00Z',
  updatedAt: '2026-01-01T10:00:00Z',
}
export function accountJson(balance = '123.45') {
  return JSON.stringify({ ...account, balance: null }).replace(
    '"balance":null',
    `"balance":${balance}`,
  )
}
