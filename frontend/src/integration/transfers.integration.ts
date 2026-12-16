import { inject, describe, expect, it } from 'vitest'
import { paymentsApi } from '@/api/payments'
import { transactionsApi } from '@/api/transactions'
import { accountsApi } from '@/api/accounts'
import { bindSession } from '@/api/session'
import type { TransferFixture } from '@/integration/transfer-fixture'
async function status(operation: () => Promise<unknown>) {
  try {
    await operation()
    return 0
  } catch (e) {
    return typeof e === 'object' && e !== null && 'status' in e ? Number(e.status) : -1
  }
}
describe('real backend transfers and idempotent recovery', () => {
  it('posts once under concurrent duplicates, replays completion/rejection and preserves balances', async () => {
    const fixture: TransferFixture = inject('transferFixture')
    let token: string | null = fixture.senderToken
    const cleanup = bindSession(
      () => token,
      () => {
        token = null
      },
    )
    const payload = {
      sourceAccountId: fixture.sourceId,
      destinationAccountId: fixture.destinationId,
      amount: '12.34',
    }
    const key = crypto.randomUUID()
    try {
      expect((await accountsApi.get(fixture.sourceId)).balance).toBe(10000n)
      const results = await Promise.all([
        paymentsApi.transfer(payload, key),
        paymentsApi.transfer(payload, key),
      ])
      expect(results[0]?.payment.status).toBe('COMPLETED')
      expect(results[0]?.payment.id).toBe(results[1]?.payment.id)
      expect(results.map((r) => r.replayed).sort()).toEqual([false, true])
      const replay = await paymentsApi.transfer(payload, key)
      expect(replay.replayed).toBe(true)
      expect(replay.payment.id).toBe(results[0]?.payment.id)
      expect((await paymentsApi.get(replay.payment.id)).amount).toBe(1234n)
      expect(await status(() => paymentsApi.transfer({ ...payload, amount: '12.35' }, key))).toBe(
        409,
      )
      const rejectKey = crypto.randomUUID()
      const rejected = await paymentsApi.transfer({ ...payload, amount: '1000.00' }, rejectKey)
      expect(rejected.payment.status).toBe('REJECTED')
      expect(rejected.payment.failureCode).toBe('INSUFFICIENT_FUNDS')
      const rejectReplay = await paymentsApi.transfer({ ...payload, amount: '1000.00' }, rejectKey)
      expect(rejectReplay.replayed).toBe(true)
      expect(rejectReplay.payment.id).toBe(rejected.payment.id)
      expect((await accountsApi.get(fixture.sourceId)).balance).toBe(8766n)
      token = fixture.recipientToken
      expect((await accountsApi.get(fixture.destinationId)).balance).toBe(1234n)
      expect((await paymentsApi.get(replay.payment.id)).status).toBe('COMPLETED')
      expect(await status(() => paymentsApi.transfer(payload, crypto.randomUUID()))).toBe(404)
    } finally {
      cleanup()
    }
  })
  it('paginates lifecycle history and shows only completed account ledger transactions', async () => {
    const fixture: TransferFixture = inject('transferFixture')
    let token: string | null = fixture.senderToken
    const cleanup = bindSession(
      () => token,
      () => {
        token = null
      },
    )
    try {
      const first = await paymentsApi.list(0, 2)
      const next = await paymentsApi.list(1, 2)
      expect(first.totalElements).toBe(4n)
      expect(first.totalPages).toBe(2)
      const all = [...first.content, ...next.content]
      expect(new Set(all.map((row) => row.id)).size).toBe(4)
      expect(all.map((row) => row.status).sort()).toEqual([
        'COMPLETED',
        'COMPLETED',
        'PENDING',
        'REJECTED',
      ])
      const ids = all.map((row) => `${row.createdAt}|${row.id}`)
      expect(ids).toEqual([...ids].sort().reverse())
      expect((await paymentsApi.get(fixture.pendingId)).status).toBe('PENDING')
      const funding = all.find((row) => row.type === 'SIMULATED_FUNDING')
      expect(funding?.sourceAccountId).toBeNull()
      const source = await transactionsApi.list(fixture.sourceId, 0, 20)
      expect(source.totalElements).toBe(2n)
      expect(source.content.map((row) => `${row.side}:${row.amount}`).sort()).toEqual([
        'CREDIT:10000',
        'DEBIT:1234',
      ])
      const notPosted = all.filter((row) => row.status !== 'COMPLETED').map((row) => row.id)
      expect(source.content.every((row) => !notPosted.includes(row.paymentId))).toBe(true)
      const transactionFirst = await transactionsApi.list(fixture.sourceId, 0, 1)
      const transactionNext = await transactionsApi.list(fixture.sourceId, 1, 1)
      expect(transactionFirst.content[0]?.id).not.toBe(transactionNext.content[0]?.id)
      token = fixture.recipientToken
      const incoming = await transactionsApi.list(fixture.destinationId, 0, 20)
      expect(incoming.content).toHaveLength(1)
      expect(incoming.content[0]?.side).toBe('CREDIT')
      expect(incoming.content[0]?.amount).toBe(1234n)
      const recipient = await paymentsApi.list(0, 20)
      expect(recipient.totalElements).toBe(3n)
      expect(recipient.content.every((row) => row.type === 'TRANSFER')).toBe(true)
      expect(await status(() => transactionsApi.list(fixture.sourceId, 0, 20))).toBe(404)
      if (!funding) throw new Error('Expected fixture funding payment')
      expect(await status(() => paymentsApi.get(funding.id))).toBe(404)
      expect(await status(() => paymentsApi.get('550e8400-e29b-41d4-a716-446655440099'))).toBe(404)
    } finally {
      cleanup()
    }
  })
})
