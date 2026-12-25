import { randomUUID, createHash } from 'node:crypto'
import { test, expect } from '@playwright/test'
import { z } from 'zod'
import { fixture } from './environment.ts'
import {
  adminToken,
  balances,
  fund,
  go,
  id,
  login,
  logout,
  postings,
  register,
  reviewFunding,
  reviewTransfer,
  sql,
  transfer,
} from './helpers.ts'

test('complete customer registration, account, admin funding, transfer, histories and logout', async ({
  page,
  request,
}) => {
  const bob = await register(request)
  const email = `${randomUUID()}@browser.securepay.test`
  const password = `Browser-only-${randomUUID()}!`
  await page.goto('/auth/register')
  await page.getByLabel(/^First name/).fill('Journey')
  await page.getByLabel(/^Last name/).fill('Customer')
  await page.getByLabel(/^Email/).fill(email)
  await page.getByLabel(/^Password/).fill(password)
  await page.getByRole('button', { name: 'Create account', exact: true }).click()
  await expect(page.getByText('Registration complete. Sign in to continue.')).toBeVisible()
  await page.getByRole('link', { name: 'Sign in', exact: true }).click()
  await login(page, { email, password })
  await page.getByRole('button', { name: 'Create account', exact: true }).click()
  const created = page.waitForResponse(
    (r) => r.request().method() === 'POST' && r.url().endsWith('/api/accounts'),
  )
  await page.getByRole('button', { name: 'Confirm creation' }).click()
  const { id: accountId } = z.object({ id }).parse(await (await created).json())
  const alice = { accountId, email, password }
  await expect(page.getByText('Account created successfully.')).toBeVisible()
  await logout(page)
  await login(page, { email: fixture.adminEmail, password: fixture.adminPassword })
  await reviewFunding(page, accountId, '100.10')
  await page.getByRole('button', { name: 'Confirm simulated funding' }).click()
  await expect(page.getByLabel('Status: Completed')).toBeVisible()
  await page.getByRole('link', { name: 'View administrator payment details' }).click()
  await expect(page.getByRole('heading', { name: 'Administrator payment details' })).toBeVisible()
  await expect(page.getByText('Simulated funding · €100.10')).toBeVisible()
  await logout(page)
  await login(page, alice)
  await reviewTransfer(page, alice, bob.accountId, '12.34')
  let posts = 0
  await page.route('**/api/payments/transfers', async (route) => {
    posts++
    await route.continue()
  })
  await page.getByRole('button', { name: 'Confirm transfer', exact: true }).evaluate((button) => {
    ;(button as HTMLButtonElement).click()
    ;(button as HTMLButtonElement).click()
  })
  await expect(page.getByText(/Transfer completed\./)).toBeVisible()
  expect(posts).toBe(1)
  await page.getByRole('link', { name: 'View payment details', exact: true }).click()
  await expect(page.getByText('Customer transfer · €12.34')).toBeVisible()
  await go(page, '/payments')
  await expect(
    page.getByRole('list', { name: 'Payment history' }).getByLabel('Status: Completed'),
  ).toHaveCount(2)
  await go(page, `/accounts/${accountId}`)
  await expect(page.getByText('€87.76', { exact: true })).toBeVisible()
  await expect(page.getByText('−€12.34 · EUR')).toBeVisible()
  await expect(page.getByText('+€100.10 · EUR')).toBeVisible()
  balances(alice, bob, '87.76', '12.34')
  postings(accountId, 2)
  postings(bob.accountId, 1)
  await logout(page)
  await expect(page.getByText('€87.76', { exact: true })).toHaveCount(0)
})

test('lost committed response, session switching, history navigation and explicit same-key recovery', async ({
  page,
  request,
}) => {
  const alice = await register(request),
    bob = await register(request)
  await fund(request, alice.accountId, '20.00')
  await page.goto('/auth/login')
  await login(page, alice)
  await reviewTransfer(page, alice, bob.accountId, '1.23')
  const attempts: { body: string | null; key: string | undefined }[] = []
  await page.route('**/api/payments/transfers', async (route) => {
    attempts.push({
      body: route.request().postData(),
      key: route.request().headers()['idempotency-key'],
    })
    if (attempts.length === 1) {
      const response = await route.fetch()
      expect(response.status()).toBe(201)
      await route.abort('failed')
    } else await route.continue()
  })
  await page.getByRole('button', { name: 'Confirm transfer', exact: true }).click()
  await expect(page.getByText(/Money may already have moved/)).toBeVisible()
  await go(page, '/payments')
  await expect(page.getByRole('list', { name: 'Payment history' })).toBeVisible()
  await go(page, '/transfers')
  await expect(page.getByText(/Money may already have moved/)).toBeVisible()
  expect(attempts).toHaveLength(1)
  await logout(page)
  await login(page, bob)
  await go(page, '/dashboard')
  await expect(page.getByText('€1.23', { exact: true }).first()).toBeVisible()
  await expect(page.getByText('€18.77', { exact: true })).toHaveCount(0)
  await go(page, '/transfers')
  await expect(page.getByText(/earlier transfer is unresolved/)).toBeVisible()
  await expect(page.getByRole('button', { name: 'Retry original transfer' })).toHaveCount(0)
  await logout(page)
  await login(page, alice)
  await go(page, '/transfers')
  await page.getByRole('button', { name: 'Retry original transfer' }).click()
  await expect(page.getByText(/original payment was returned/)).toBeVisible()
  expect(attempts).toHaveLength(2)
  expect(attempts[0]).toEqual(attempts[1])
  balances(alice, bob, '18.77', '1.23')
  postings(alice.accountId, 2)
})

test('durable insufficient funds after review and conflicting idempotency reuse', async ({
  page,
  request,
}) => {
  const alice = await register(request),
    bob = await register(request)
  await fund(request, alice.accountId, '20.00')
  await page.goto('/auth/login')
  await login(page, alice)
  await reviewTransfer(page, alice, bob.accountId, '15.00')
  const key = randomUUID()
  const result = await transfer(request, alice, bob.accountId, '10.00', key)
  expect(result.status()).toBe(201)
  await page.getByRole('button', { name: 'Confirm transfer', exact: true }).click()
  await expect(
    page.getByText(/Transfer rejected. The source account has insufficient funds/),
  ).toBeVisible()
  expect((await transfer(request, alice, bob.accountId, '10.01', key)).status()).toBe(409)
  const paymentId = z.object({ id }).parse(await result.json()).id
  expect(sql(`SELECT count(*) FROM ledger_journals WHERE payment_id='${paymentId}'`)).toBe('1')
  balances(alice, bob, '10.00', '10.00')
  postings(alice.accountId, 2)
})

test('pending intent recovers through a 503 Location without duplicate postings', async ({
  page,
  request,
}) => {
  const alice = await register(request),
    bob = await register(request)
  await fund(request, alice.accountId, '5.00')
  await page.goto('/auth/login')
  await login(page, alice)
  await reviewTransfer(page, alice, bob.accountId, '1.23')
  let first = true
  const paymentId = randomUUID()
  const attempts: string[] = []
  await page.route('**/api/payments/transfers', async (route) => {
    const key = id.parse(route.request().headers()['idempotency-key'])
    attempts.push(key)
    if (first) {
      first = false
      const hash = createHash('sha256')
        .update(`TRANSFER\n${alice.id}\n${alice.accountId}\n${bob.accountId}\n1.23\nEUR`)
        .digest('hex')
      sql(
        `INSERT INTO payments(id,initiated_by,type,source_account_id,destination_account_id,amount,idempotency_key,request_hash) VALUES('${paymentId}','${alice.id}','TRANSFER','${alice.accountId}','${bob.accountId}',1.23,'${key}',decode('${hash}','hex'))`,
      )
      await route.fulfill({
        status: 503,
        headers: { Location: `/api/payments/${paymentId}` },
        body: '{}',
      })
    } else await route.continue()
  })
  await page.getByRole('button', { name: 'Confirm transfer', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Check payment status' })).toBeVisible()
  await page.getByRole('button', { name: 'Check payment status' }).click()
  await expect(page.getByText(/The payment is pending/)).toBeVisible()
  expect(sql(`SELECT count(*) FROM ledger_journals WHERE payment_id='${paymentId}'`)).toBe('0')
  await page.getByRole('button', { name: 'Retry original transfer' }).click()
  await expect(page.getByText(/Transfer completed\./)).toBeVisible()
  expect(attempts).toHaveLength(2)
  expect(attempts[0]).toBe(attempts[1])
  balances(alice, bob, '3.77', '1.23')
  postings(alice.accountId, 2)
})

test('exact maximum funding and funding response-loss replay', async ({ page, request }) => {
  const alice = await register(request),
    bob = await register(request)
  await page.goto('/auth/login')
  await login(page, { email: fixture.adminEmail, password: fixture.adminPassword })
  await reviewFunding(page, alice.accountId, '99999999999999999.99')
  const attempts: { body: string | null; key: string | undefined }[] = []
  await page.route('**/api/admin/payments/funding', async (route) => {
    attempts.push({
      body: route.request().postData(),
      key: route.request().headers()['idempotency-key'],
    })
    if (attempts.length === 1) {
      const response = await route.fetch()
      expect(response.status()).toBe(201)
      await route.abort('failed')
    } else await route.continue()
  })
  await page.getByRole('button', { name: 'Confirm simulated funding' }).click()
  await expect(page.getByRole('button', { name: 'Retry original funding' })).toBeVisible()
  await page.getByRole('button', { name: 'Retry original funding' }).click()
  await expect(page.getByText(/No duplicate funding was created/)).toBeVisible()
  expect(attempts).toHaveLength(2)
  expect(attempts[0]).toEqual(attempts[1])
  expect(attempts[0]?.body).toContain('99999999999999999.99')
  await logout(page)
  await login(page, alice)
  await expect(page.getByText('€99,999,999,999,999,999.99', { exact: true }).first()).toBeVisible()
  await reviewTransfer(page, alice, bob.accountId, '0.01')
  await page.getByRole('button', { name: 'Confirm transfer', exact: true }).click()
  await expect(page.getByText(/Transfer completed\./)).toBeVisible()
  balances(alice, bob, '99999999999999999.98', '0.01')
  postings(alice.accountId, 2)
})

test('ownership isolation, customer/admin authorization and missing authentication', async ({
  page,
  request,
}) => {
  const alice = await register(request),
    bob = await register(request)
  const paymentId = await fund(request, alice.accountId, '2.00')
  await page.goto(`/accounts/${alice.accountId}`)
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible()
  expect((await request.get('/api/payments')).status()).toBe(401)
  await login(page, bob)
  await go(page, `/accounts/${alice.accountId}`)
  await expect(page.getByText(/could not be found or is not available to you/)).toBeVisible()
  await go(page, `/payments/${paymentId}`)
  await expect(page.getByRole('alert', { name: 'History unavailable' })).toBeVisible()
  await go(page, '/admin/funding', '/dashboard')
  await expect(page.getByRole('heading', { name: 'Dashboard', exact: true })).toBeVisible()
  const headers = { Authorization: `Bearer ${bob.token}` }
  expect((await request.get(`/api/accounts/${alice.accountId}`, { headers })).status()).toBe(404)
  expect(
    (await request.get(`/api/accounts/${alice.accountId}/transactions`, { headers })).status(),
  ).toBe(404)
  expect((await request.get('/api/admin/status', { headers })).status()).toBe(403)
  expect((await request.get(`/api/admin/payments/${paymentId}`, { headers })).status()).toBe(403)
  expect(
    (
      await request.post('/api/admin/payments/funding', {
        headers: { ...headers, 'Idempotency-Key': randomUUID() },
        data: { destinationAccountId: bob.accountId, amount: 1 },
      })
    ).status(),
  ).toBe(403)
  expect((await transfer(request, bob, alice.accountId, '0.01')).status()).toBe(201) // owned source with insufficient funds: durable rejection
  expect(
    (
      await request.post('/api/payments/transfers', {
        headers: { ...headers, 'Idempotency-Key': randomUUID() },
        data: {
          sourceAccountId: alice.accountId,
          destinationAccountId: bob.accountId,
          amount: 0.01,
        },
      })
    ).status(),
  ).toBe(404)
  const token = await adminToken(request)
  expect(
    (
      await request.get('/api/accounts', { headers: { Authorization: `Bearer ${token}` } })
    ).status(),
  ).toBe(403)
  await go(page, '/accounts')
  await expect(
    page.getByRole('list', { name: 'Your accounts' }).getByText('€0.00', { exact: true }),
  ).toBeVisible()
})

test('network failures are safe and read-only retry succeeds', async ({ page, request }) => {
  const alice = await register(request)
  await page.goto('/auth/login')
  await page.route('**/api/auth/login', (route) => route.abort('failed'))
  await page.getByLabel(/^Email/).fill(alice.email)
  await page.getByLabel(/^Password/).fill(alice.password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page.getByText(/Unable to connect/)).toBeVisible()
  await page.unroute('**/api/auth/login')
  await page.getByLabel(/^Password/).fill(alice.password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Dashboard', exact: true })).toBeVisible()
  await page.route('**/api/accounts', (route) => route.abort('failed'))
  await go(page, '/accounts')
  await expect(page.getByRole('button', { name: 'Try again' })).toBeVisible()
  await page.unroute('**/api/accounts')
  await page.getByRole('button', { name: 'Try again' }).click()
  await expect(
    page.getByRole('list', { name: 'Your accounts' }).getByText('€0.00', { exact: true }),
  ).toBeVisible()
})

test('session expiry clears private views and reload preserves only a conservative recovery marker', async ({
  page,
  request,
}) => {
  const alice = await register(request),
    bob = await register(request)
  await fund(request, alice.accountId, '3.00')
  await page.clock.install()
  await page.goto('/auth/login')
  await login(page, alice)
  await page.route('**/api/auth/refresh', (route) =>
    route.fulfill({ status: 401, contentType: 'application/json', body: '{}' }),
  )
  await page.clock.fastForward(61000)
  await expect(page.getByText('Your session expired. Please sign in again.')).toBeVisible()
  await expect(page.getByText('€3.00', { exact: true })).toHaveCount(0)
  await page.unroute('**/api/auth/refresh')
  await page.clock.setSystemTime(new Date())
  await login(page, alice)
  await reviewTransfer(page, alice, bob.accountId, '1.00')
  await page.route('**/api/payments/transfers', (route) => route.abort('failed'))
  await page.getByRole('button', { name: 'Confirm transfer', exact: true }).click()
  await expect(page.getByText(/Money may already have moved/)).toBeVisible()
  await page.reload()
  await expect(page.getByRole('button', { name: 'My profile' })).toBeVisible()
  await go(page, '/transfers')
  await expect(page.getByText(/earlier transfer is unresolved/)).toBeVisible()
  expect(
    await page.evaluate(() => ({
      local: Object.keys(localStorage),
      session: Object.keys(sessionStorage),
    })),
  ).toEqual({ local: [], session: ['securepay.transfer.unresolved'] })
  balances(alice, bob, '3.00', '0.00')
})

test('payment and transaction pagination use real ledger-backed rows', async ({
  page,
  request,
}) => {
  const alice = await register(request)
  for (let i = 0; i < 11; i++) await fund(request, alice.accountId, '0.01')
  await page.goto('/auth/login')
  await login(page, alice)
  await go(page, '/payments')
  const payments = page.getByRole('list', { name: 'Payment history' })
  await page.getByRole('combobox', { name: 'Rows per page' }).click()
  await page.getByRole('option', { name: '10', exact: true }).click()
  await expect(payments.getByRole('listitem')).toHaveCount(10)
  const first = await payments.getByRole('link').first().getAttribute('href')
  await page.getByRole('button', { name: 'Next page' }).click()
  await expect(payments.getByRole('listitem')).toHaveCount(1)
  expect(await payments.getByRole('link').getAttribute('href')).not.toBe(first)
  await page.getByRole('button', { name: 'First page' }).click()
  await expect(payments.getByRole('listitem')).toHaveCount(10)
  await go(page, `/accounts/${alice.accountId}`)
  await expect(page.getByText('€0.11', { exact: true })).toBeVisible()
  const transactions = page.getByRole('list', { name: 'Account transactions' })
  await page.getByRole('combobox', { name: 'Rows per page' }).click()
  await page.getByRole('option', { name: '10', exact: true }).click()
  await expect(transactions.getByRole('listitem')).toHaveCount(10)
  await page.getByRole('button', { name: 'Next page' }).click()
  await expect(transactions.getByRole('listitem')).toHaveCount(1)
  await expect(transactions.getByText('Incoming · Credit')).toBeVisible()
  postings(alice.accountId, 11)
})
