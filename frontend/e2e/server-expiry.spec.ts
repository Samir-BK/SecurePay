import { test, expect } from '@playwright/test'
import { z } from 'zod'
import { register } from './helpers.ts'
test('actual backend JWT expiry rejects a previously valid session', async ({ request }) => {
  test.setTimeout(150000)
  const alice = await register(request)
  expect(
    (
      await request.get('/api/accounts', { headers: { Authorization: `Bearer ${alice.token}` } })
    ).status(),
  ).toBe(200)
  const payload = z
    .object({ exp: z.number() })
    .parse(
      JSON.parse(Buffer.from(alice.token.split('.')[1] ?? '', 'base64url').toString()) as unknown,
    )
  // The unchanged default Spring JWT validator allows 60 seconds of clock skew.
  // Deliberately use real elapsed time here; browser clock tests cover immediate UI cleanup separately.
  await new Promise((resolve) =>
    setTimeout(resolve, Math.max(0, payload.exp * 1000 - Date.now() + 61200)),
  )
  expect(
    (
      await request.get('/api/accounts', { headers: { Authorization: `Bearer ${alice.token}` } })
    ).status(),
  ).toBe(401)
})
