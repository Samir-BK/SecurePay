import { fixture } from './environment.ts'
import { test, expect } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'
import { id, ownContainer, docker, actor, fund, stage, paymentSchema } from './helpers.ts'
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
        // Pending intents refresh through bounded GETs. A manual button may disappear
        // as an in-flight refresh completes; assert the actual outcome instead.
        // The uncertain-review journey separately verifies explicit manual reconciliation.
        if (highRisk) {
          await expect(page.getByText(/The payment is under review/)).toBeVisible()
          await expect(page.getByText(/Transfer completed\./)).toHaveCount(0)
        } else if (outcome === 'REJECTED')
          await expect(page.getByText(/Transfer rejected\./)).toBeVisible()
        else await expect(page.getByText(/Transfer completed\./)).toBeVisible()
        await page.getByRole('link', { name: 'View payment details', exact: true }).click()
        await expect(
          page.getByLabel(
            highRisk
              ? 'Status: Under review'
              : outcome === 'REJECTED'
                ? 'Status: Unsuccessful'
                : 'Status: Completed',
          ),
        ).toBeVisible()
        if (highRisk) await expect(page.getByText(/This payment is under review/)).toBeVisible()
        await page.getByRole('button', { name: 'My profile' }).click()
        await page.getByRole('menuitem', { name: 'Sign out' }).click()
        await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible()
      } finally {
        docker('start', fixture.worker)
      }
    },
  )
}
