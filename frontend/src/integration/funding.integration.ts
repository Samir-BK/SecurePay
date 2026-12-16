import { inject, describe, expect, it } from 'vitest'
import { adminApi } from '@/api/admin'
import { accountsApi } from '@/api/accounts'
import { bindSession } from '@/api/session'
import type { FundingFixture } from '@/integration/funding-fixture'
async function status(operation: () => Promise<unknown>) {
  try {
    await operation()
    return 0
  } catch (e) {
    return typeof e === 'object' && e !== null && 'status' in e ? Number(e.status) : -1
  }
}
describe('real administrator funding and authorization', () => {
  it('credits once, recovers an existing pending intent, and rejects customers from administrator APIs', async () => {
    const fixture: FundingFixture = inject('fundingFixture')
    let token: string | null = fixture.adminToken
    const cleanup = bindSession(
      () => token,
      () => {
        token = null
      },
    )
    try {
      expect(await adminApi.status()).toEqual({
        status: 'UP',
        message: 'Administrator access granted',
      })
      const payload = { destinationAccountId: fixture.destinationId, amount: '25.67' }
      const key = crypto.randomUUID()
      const results = await Promise.all([adminApi.fund(payload, key), adminApi.fund(payload, key)])
      expect(results[0]?.payment.id).toBe(results[1]?.payment.id)
      expect(results.map((r) => r.replayed).sort()).toEqual([false, true])
      expect(results[0]?.payment.status).toBe('COMPLETED')
      const replay = await adminApi.fund(payload, key)
      expect(replay.replayed).toBe(true)
      expect(replay.payment.amount).toBe(2567n)
      expect((await adminApi.get(replay.payment.id)).type).toBe('SIMULATED_FUNDING')
      expect(await status(() => adminApi.fund({ ...payload, amount: '25.68' }, key))).toBe(409)
      const rejectedKey = crypto.randomUUID()
      const rejectedPayload = { destinationAccountId: fixture.frozenId, amount: '1.00' }
      const rejected = await adminApi.fund(rejectedPayload, rejectedKey)
      expect(rejected.payment.status).toBe('REJECTED')
      expect(rejected.payment.failureCode).toBe('ACCOUNT_NOT_ACTIVE')
      expect((await adminApi.fund(rejectedPayload, rejectedKey)).replayed).toBe(true)
      expect((await adminApi.get(fixture.pendingId)).status).toBe('PENDING')
      const recovered = await adminApi.fund(
        { destinationAccountId: fixture.destinationId, amount: '0.01' },
        fixture.pendingKey,
      )
      expect(recovered.replayed).toBe(true)
      expect(recovered.payment.id).toBe(fixture.pendingId)
      expect(recovered.payment.status).toBe('COMPLETED')
      token = fixture.customerToken
      expect((await accountsApi.get(fixture.destinationId)).balance).toBe(2568n)
      expect((await accountsApi.get(fixture.frozenId)).balance).toBe(0n)
      expect(await status(() => adminApi.status())).toBe(403)
      expect(await status(() => adminApi.get(replay.payment.id))).toBe(403)
      expect(await status(() => adminApi.fund(payload, crypto.randomUUID()))).toBe(403)
    } finally {
      cleanup()
    }
  })
})
