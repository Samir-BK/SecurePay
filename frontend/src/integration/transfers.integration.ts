import { inject, describe, expect, it } from 'vitest'
import { paymentsApi } from '@/api/payments'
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
})
