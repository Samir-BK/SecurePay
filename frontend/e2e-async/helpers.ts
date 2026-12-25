import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { expect } from '@playwright/test'
import type { APIRequestContext } from '@playwright/test'
import { z } from 'zod'
import { fixture } from './environment.ts'
export const id = z.string().uuid()
export const paymentSchema = z.object({ id, status: z.enum(['PENDING', 'COMPLETED', 'REJECTED']) })
export const accountSchema = z.object({ id, accountNumber: z.string() })
export function docker(...args: string[]) {
  return execFileSync('docker', args, { encoding: 'utf8' }).trim()
}
export function ownContainer(container: string) {
  expect(
    docker(
      'inspect',
      '--format',
      '{{ index .Config.Labels "com.docker.compose.project" }}',
      container,
    ),
  ).toBe(fixture.project)
}
export function stage(payment: string) {
  const container = `${fixture.project}-financial`
  ownContainer(container)
  return docker(
    'exec',
    container,
    'psql',
    '-U',
    'phase7',
    '-d',
    'securepay_phase7_test',
    '-Atc',
    `SELECT stage FROM transfer_workflows WHERE payment_id='${id.parse(payment)}'`,
  )
}
export async function csrfHeaders(request: APIRequestContext) {
  const response = await request.get('/api/auth/csrf')
  const { token } = z.object({ token: z.string() }).parse(await response.json())
  // Fixture logins are independent devices; never revoke another fixture's session.
  return { 'X-CSRF-TOKEN': token, Cookie: `securepay_csrf=${token}` }
}
export async function actor(request: APIRequestContext) {
  const credentials = {
    firstName: 'Async',
    lastName: 'Browser',
    email: `${randomUUID()}@browser.securepay.test`,
    password: `Browser-${randomUUID()}!`,
  }
  const registration = await request.post('/api/auth/register', { data: credentials })
  expect(registration.status()).toBe(201)
  const user = z.object({ id, role: z.literal('CUSTOMER') }).parse(await registration.json())
  const response = await request.post('/api/auth/login', {
    headers: await csrfHeaders(request),
    data: { email: credentials.email, password: credentials.password },
  })
  const { accessToken } = z.object({ accessToken: z.string() }).parse(await response.json())
  const account = await request.post('/api/accounts', {
    headers: { Authorization: `Bearer ${accessToken}` },
  })
  return {
    ...credentials,
    userId: user.id,
    token: accessToken,
    ...accountSchema.parse(await account.json()),
  }
}
export async function fund(request: APIRequestContext, account: string, amount: string) {
  const login = await request.post('/api/auth/login', {
    headers: await csrfHeaders(request),
    data: { email: fixture.adminEmail, password: fixture.adminPassword },
  })
  const { accessToken } = z.object({ accessToken: z.string() }).parse(await login.json())
  const response = await request.post('/api/admin/payments/funding', {
    headers: { Authorization: `Bearer ${accessToken}`, 'Idempotency-Key': randomUUID() },
    data: { destinationAccountId: account, amount },
  })
  expect(response.status()).toBe(201)
  expect(paymentSchema.parse(await response.json()).status).toBe('COMPLETED')
}
