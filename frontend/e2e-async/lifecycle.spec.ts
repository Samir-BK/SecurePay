import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { test, expect } from '@playwright/test'
import type { APIRequestContext } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'
import { z } from 'zod'
import { fixture } from './environment.ts'
const id = z.string().uuid()
const paymentSchema = z.object({ id, status: z.enum(['PENDING', 'COMPLETED', 'REJECTED']) })
const accountSchema = z.object({ id, accountNumber: z.string() })
function docker(...args: string[]) {
  return execFileSync('docker', args, { encoding: 'utf8' }).trim()
}
function ownContainer(container: string) {
  expect(
    docker(
      'inspect',
      '--format',
      '{{ index .Config.Labels "com.docker.compose.project" }}',
      container,
    ),
  ).toBe(fixture.project)
}
function stage(payment: string) {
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
async function actor(request: APIRequestContext) {
  const credentials = {
    firstName: 'Async',
    lastName: 'Browser',
    email: `${randomUUID()}@browser.securepay.test`,
    password: `Browser-${randomUUID()}!`,
  }
  expect((await request.post('/api/auth/register', { data: credentials })).status()).toBe(201)
  const response = await request.post('/api/auth/login', {
    data: { email: credentials.email, password: credentials.password },
  })
  const { accessToken } = z.object({ accessToken: z.string() }).parse(await response.json())
  const account = await request.post('/api/accounts', {
    headers: { Authorization: `Bearer ${accessToken}` },
  })
  return { ...credentials, token: accessToken, ...accountSchema.parse(await account.json()) }
}
async function fund(request: APIRequestContext, account: string, amount: string) {
  const login = await request.post('/api/auth/login', {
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
for (const outcome of ['COMPLETED', 'PENDING', 'REJECTED'] as const) {
  const highRisk = outcome === 'PENDING'
  test(
    outcome === 'REJECTED'
      ? 'approved pending payment shows durable posting rejection after account freeze'
      : highRisk
        ? 'real review decision stays pending without a completion claim'
        : 'real pending retry becomes completed after scorer restart',
    async ({ page, request }) => {
      ownContainer(fixture.worker)
      docker('stop', '--time', '60', fixture.worker)
      try {
        const sender = await actor(request),
          recipient = await actor(request)
        await fund(request, sender.id, highRisk ? '1000.00' : '100.00')
        if (!highRisk) await fund(request, recipient.id, '20.00')
        await page.goto('/auth/login')
        await page.getByLabel(/^Email/).fill(sender.email)
        await page.getByLabel(/^Password/).fill(sender.password)
        await page.getByRole('button', { name: 'Sign in', exact: true }).click()
        await expect(page.getByRole('button', { name: 'My profile' })).toBeVisible()
        await page.evaluate(() => {
          history.pushState(null, '', '/transfers')
          window.dispatchEvent(new PopStateEvent('popstate'))
        })
        await page.getByRole('combobox', { name: /Source account/ }).click()
        await page.getByRole('option', { name: new RegExp(sender.accountNumber) }).click()
        await page.getByLabel(/^Recipient account ID/).fill(recipient.id)
        await page.getByLabel(/^Amount/).fill(highRisk ? '1000.00' : '10.25')
        await page.getByRole('button', { name: 'Review transfer', exact: true }).click()
        const attempts: { body: string | null; key: string | undefined }[] = []
        await page.route('**/api/payments/transfers', async (route) => {
          attempts.push({
            body: route.request().postData(),
            key: route.request().headers()['idempotency-key'],
          })
          await route.continue()
        })
        const accepted = page.waitForResponse(
          (response) =>
            response.url().endsWith('/api/payments/transfers') && response.status() === 201,
        )
        await page
          .getByRole('button', { name: 'Confirm transfer', exact: true })
          .evaluate((button) => {
            ;(button as HTMLButtonElement).click()
            ;(button as HTMLButtonElement).click()
          })
        const payment = paymentSchema.parse(await (await accepted).json())
        expect(payment.status).toBe('PENDING')
        await expect(page.getByText(/The payment is pending/)).toBeVisible()
        expect(attempts).toHaveLength(1)
        await expect(page.getByText(/Transfer completed\./)).toHaveCount(0)
        await page.getByRole('button', { name: 'Retry original transfer' }).click()
        await expect.poll(() => attempts.length).toBe(2)
        await expect(page.getByText(/The payment is pending/)).toBeVisible()
        expect(attempts[0]).toEqual(attempts[1])
        const axe = await new AxeBuilder({ page })
          .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
          .analyze()
        expect(axe.violations).toEqual([])
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(
          true,
        )
        if (outcome === 'REJECTED') {
          const container = `${fixture.project}-financial`
          ownContainer(container)
          // Test-only account status change; no balance/assessment edits or runtime endpoint.
          docker(
            'exec',
            container,
            'psql',
            '-v',
            'ON_ERROR_STOP=1',
            '-U',
            'phase7',
            '-d',
            'securepay_phase7_test',
            '-Atc',
            `UPDATE bank_accounts SET status='FROZEN' WHERE id='${id.parse(sender.id)}'`,
          )
        }
        docker('start', fixture.worker)
        await expect
          .poll(() => stage(payment.id), { timeout: 40000 })
          .toBe(highRisk ? 'REVIEW_REQUIRED' : outcome)
        await page.getByRole('button', { name: 'Check payment status' }).click()
        if (highRisk) {
          await expect(page.getByText(/The payment is pending/)).toBeVisible()
          await expect(page.getByText(/Transfer completed\./)).toHaveCount(0)
        } else if (outcome === 'REJECTED')
          await expect(page.getByText(/Transfer rejected\./)).toBeVisible()
        else await expect(page.getByText(/Transfer completed\./)).toBeVisible()
        await page.getByRole('link', { name: 'View payment details', exact: true }).click()
        await expect(
          page.getByLabel(
            highRisk
              ? 'Status: Pending'
              : outcome === 'REJECTED'
                ? 'Status: Rejected'
                : 'Status: Completed',
          ),
        ).toBeVisible()
        if (highRisk) await expect(page.getByText(/Pending lifecycle record/)).toBeVisible()
        await page.getByRole('button', { name: 'My profile' }).click()
        await page.getByRole('menuitem', { name: 'Sign out' }).click()
        await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible()
      } finally {
        docker('start', fixture.worker)
      }
    },
  )
}
