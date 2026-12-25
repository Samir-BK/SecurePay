import { QueryClient } from '@tanstack/react-query'
import { describe, expect, it } from 'vitest'
import { authApi } from '@/api/auth'
import { env } from '@/config/env'
import { authResponseSchema } from '@/schemas/auth'
import { z } from 'zod'
import { accountsApi } from '@/api/accounts'
import { bindSession } from '@/api/session'
import { formatMoney, sumBalances } from '@/utils/money'
function password() {
  return Array.from(crypto.getRandomValues(new Uint8Array(24)), (n) =>
    n.toString(16).padStart(2, '0'),
  ).join('')
}
async function customer() {
  const input = {
    firstName: 'Account',
    lastName: 'Smoke',
    email: `${crypto.randomUUID()}@securepay.test`,
    password: password(),
  }
  await authApi.register(input)
  // Separate cookie jars/devices: ownership checks require both sessions to remain active.
  const csrf = z
    .object({ token: z.string() })
    .parse(await fetch(`${env.VITE_API_BASE_URL}/auth/csrf`).then((response) => response.json()))
  const response = await fetch(`${env.VITE_API_BASE_URL}/auth/login`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-CSRF-TOKEN': csrf.token,
      Cookie: `securepay_csrf=${csrf.token}`,
    },
    body: JSON.stringify({ email: input.email, password: input.password }),
  })
  if (!response.ok) throw new Error('Independent fixture login failed')
  return authResponseSchema.parse(await response.json())
}
async function failureStatus(operation: () => Promise<unknown>) {
  try {
    await operation()
    return 0
  } catch (e) {
    return typeof e === 'object' && e !== null && 'status' in e ? Number(e.status) : -1
  }
}
describe('real backend account lifecycle via Vite proxy', () => {
  it('lists, creates and retrieves accounts with exact balances and isolates two customers', async () => {
    const first = await customer()
    const second = await customer()
    let token: string | null = first.accessToken
    const cleanup = bindSession(
      () => token,
      () => {
        token = null
      },
    )
    const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    try {
      const key = ['accounts', first.user.id, 'list']
      expect(await cache.fetchQuery({ queryKey: key, queryFn: () => accountsApi.list() })).toEqual(
        [],
      )
      const created = await accountsApi.create()
      expect(created.balance).toBe(0n)
      expect(created.currency).toBe('EUR')
      expect(created.status).toBe('ACTIVE')
      expect(created.accountNumber).toMatch(/^\d{20}$/)
      expect(Object.keys(created).sort()).toEqual(
        ['id', 'accountNumber', 'currency', 'balance', 'status', 'createdAt', 'updatedAt'].sort(),
      )
      expect((await accountsApi.get(created.id)).id).toBe(created.id)
      const next = await accountsApi.create()
      expect(next.id !== created.id && next.accountNumber !== created.accountNumber).toBe(true)
      await cache.invalidateQueries({ queryKey: key })
      const listed = await cache.fetchQuery({ queryKey: key, queryFn: () => accountsApi.list() })
      expect(listed).toHaveLength(2)
      expect(formatMoney(sumBalances(listed.map((a) => a.balance)))).toBe('€0.00')
      token = second.accessToken
      expect(await accountsApi.list()).toEqual([])
      expect(await failureStatus(() => accountsApi.get(created.id))).toBe(404)
      expect(
        await failureStatus(() => accountsApi.get('550e8400-e29b-41d4-a716-446655440099')),
      ).toBe(404)
      const own = await accountsApi.create()
      expect((await accountsApi.list()).map((a) => a.id)).toEqual([own.id])
      token = first.accessToken
      expect(await failureStatus(() => accountsApi.get(own.id))).toBe(404)
      expect(await accountsApi.list()).toHaveLength(2)
    } finally {
      cleanup()
      cache.clear()
    }
  })
})
