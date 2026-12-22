import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { expect } from '@playwright/test'
import type { APIRequestContext, Page } from '@playwright/test'
import { z } from 'zod'
import { fixture } from './environment.ts'
export const id = z.string().uuid()
export const identitySchema = z.object({ id, email: z.string(), firstName: z.string() })
export type Actor = z.infer<typeof identitySchema> & {
  password: string
  token: string
  accountId: string
}
export function sql(statement: string) {
  return execFileSync(
    'docker',
    [
      'exec',
      fixture.container,
      'psql',
      '-v',
      'ON_ERROR_STOP=1',
      '-U',
      'smoke',
      '-d',
      'securepay_auth_smoke',
      '-Atc',
      statement,
    ],
    { encoding: 'utf8' },
  ).trim()
}
export async function register(request: APIRequestContext): Promise<Actor> {
  const email = `${randomUUID()}@browser.securepay.test`
  const password = `Browser-only-${randomUUID()}!`
  const response = await request.post('/api/auth/register', {
    data: { firstName: 'Browser', lastName: 'Customer', email, password },
  })
  expect(response.status()).toBe(201)
  const user = identitySchema.parse(await response.json())
  const login = await request.post('/api/auth/login', {
    data: { email, password },
    headers: await csrfHeaders(request),
  })
  const { accessToken: token } = z.object({ accessToken: z.string() }).parse(await login.json())
  const account = await request.post('/api/accounts', {
    headers: { Authorization: `Bearer ${token}` },
  })
  const { id: accountId } = z.object({ id }).parse(await account.json())
  return { ...user, password, token, accountId }
}
export async function adminToken(request: APIRequestContext) {
  const response = await request.post('/api/auth/login', {
    headers: await csrfHeaders(request),
    data: { email: fixture.adminEmail, password: fixture.adminPassword },
  })
  return z.object({ accessToken: z.string() }).parse(await response.json()).accessToken
}
export async function fund(request: APIRequestContext, accountId: string, amount: string) {
  const token = await adminToken(request)
  const response = await request.post('/api/admin/payments/funding', {
    headers: {
      Authorization: `Bearer ${token}`,
      'Idempotency-Key': randomUUID(),
      'Content-Type': 'application/json',
    },
    data: `{"destinationAccountId":"${id.parse(accountId)}","amount":${amount}}`,
  })
  expect(response.status()).toBe(201)
  return z.object({ id, status: z.literal('COMPLETED') }).parse(await response.json()).id
}
export async function transfer(
  request: APIRequestContext,
  actor: Actor,
  destination: string,
  amount: string,
  key = randomUUID(),
) {
  return request.post('/api/payments/transfers', {
    headers: {
      Authorization: `Bearer ${actor.token}`,
      'Idempotency-Key': key,
      'Content-Type': 'application/json',
    },
    data: `{"sourceAccountId":"${actor.accountId}","destinationAccountId":"${id.parse(destination)}","amount":${amount}}`,
  })
}
export async function login(page: Page, actor: { email: string; password: string }) {
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible()
  await page.getByLabel(/^Email/).fill(actor.email)
  await page.getByLabel(/^Password/).fill(actor.password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page.getByRole('button', { name: 'My profile' })).toBeVisible()
}
export async function logout(page: Page) {
  await page.getByRole('button', { name: 'My profile' }).click()
  await page.getByRole('menuitem', { name: 'Sign out' }).click()
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible()
}
export async function go(page: Page, path: string, expectedPath = path) {
  // SPA navigation preserves the intentionally in-memory session; a full goto would log out.
  await page.evaluate((path) => {
    history.pushState(null, '', path)
    window.dispatchEvent(new PopStateEvent('popstate'))
  }, path)
  await expect(page).toHaveURL(
    new RegExp(expectedPath.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '$'),
  )
  const title =
    expectedPath === '/dashboard'
      ? 'Dashboard'
      : expectedPath === '/accounts'
        ? 'Accounts'
        : expectedPath.startsWith('/accounts/')
          ? 'Account details'
          : expectedPath === '/transfers'
            ? 'Transfers'
            : expectedPath === '/payments'
              ? 'Payments'
              : expectedPath.startsWith('/payments/')
                ? 'Payment details'
                : expectedPath === '/admin/dashboard'
                  ? 'Admin dashboard'
                  : expectedPath === '/admin/funding'
                    ? 'Funding'
                    : 'Administrator payment details'
  await expect(page.getByRole('heading', { name: title, level: 1, exact: true })).toBeVisible()
  await expect(page.locator('[role="status"]:not([aria-label="Payment progress"])')).toHaveCount(0)
}
export async function reviewTransfer(
  page: Page,
  actor: Pick<Actor, 'accountId'>,
  destination: string,
  amount: string,
) {
  await go(page, '/transfers')
  await page.getByRole('combobox', { name: /Source account/ }).click()
  const accountNumber = sql(
    `SELECT account_number FROM bank_accounts WHERE id='${id.parse(actor.accountId)}'`,
  )
  await page.getByRole('option', { name: new RegExp(accountNumber) }).click()
  await page.getByLabel(/^Recipient account ID/).fill(destination)
  await page.getByLabel(/^Amount/).fill(amount)
  await page.getByRole('button', { name: 'Review transfer', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Review transfer', exact: true })).toBeFocused()
}
export async function reviewFunding(page: Page, destination: string, amount: string) {
  await go(page, '/admin/funding')
  await page.getByLabel(/^Destination customer account ID/).fill(destination)
  await page.getByLabel(/^Simulated amount/).fill(amount)
  await page.getByRole('button', { name: 'Review simulated funding', exact: true }).click()
  await expect(
    page.getByRole('heading', { name: 'Review simulated funding', exact: true }),
  ).toBeFocused()
}
export function balances(
  source: Pick<Actor, 'accountId'>,
  destination: Pick<Actor, 'accountId'>,
  sourceAmount: string,
  destinationAmount: string,
) {
  expect(
    sql(`SELECT balance::text FROM bank_accounts WHERE id='${id.parse(source.accountId)}'`),
  ).toBe(sourceAmount)
  expect(
    sql(`SELECT balance::text FROM bank_accounts WHERE id='${id.parse(destination.accountId)}'`),
  ).toBe(destinationAmount)
}
export function postings(accountId: string, expected: number) {
  const safe = id.parse(accountId)
  expect(
    sql(
      `SELECT count(*) FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id WHERE a.bank_account_id='${safe}'`,
    ),
  ).toBe(String(expected))
  expect(
    sql(
      `SELECT count(*) FROM bank_accounts b WHERE id='${safe}' AND balance <> (SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0) FROM ledger_accounts a JOIN ledger_entries e ON e.ledger_account_id=a.id WHERE a.bank_account_id=b.id)`,
    ),
  ).toBe('0')
}

async function csrfHeaders(request: APIRequestContext) {
  const response = await request.get('/api/auth/csrf')
  const { token } = z.object({ token: z.string() }).parse(await response.json())
  // Fixture logins are independent devices; never revoke another fixture's session.
  return { 'X-CSRF-TOKEN': token, Cookie: `securepay_csrf=${token}` }
}
