import AxeBuilder from '@axe-core/playwright'
import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import { fixture } from './environment.ts'
import { fund, go, login, logout, register, reviewFunding, reviewTransfer } from './helpers.ts'
async function reflow(page: Page) {
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= document.documentElement.clientWidth + 1,
    ),
  ).toBe(true)
}
async function audit(page: Page) {
  await expect(page.locator('#page-title')).toBeAttached()
  await expect(page.locator('[role="status"]:not([aria-label="Payment progress"])')).toHaveCount(0)
  for (const refresh of await page.getByRole('button', { name: /^Refresh/ }).all())
    await expect(refresh).toBeEnabled()
  await page.evaluate(async () => {
    await Promise.all(
      document
        .getAnimations()
        .filter((animation) => animation.effect?.getTiming().iterations !== Infinity)
        .map((animation) => animation.finished.catch(() => undefined)),
    )
  })
  const results = await new AxeBuilder({ page })
    .withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa', 'best-practice'])
    .analyze()
  expect(
    results.violations.map((v) => ({
      id: v.id,
      targets: v.nodes.map((n) => ({ target: n.target, summary: n.failureSummary, html: n.html })),
    })),
  ).toEqual([])
  await reflow(page)
}
test('rendered customer/admin routes, contrast, dialogs, keyboard and touch navigation', async ({
  page,
  request,
}, testInfo) => {
  test.setTimeout(120000)
  const alice = await register(request),
    bob = await register(request)
  const paymentId = await fund(request, alice.accountId, '10.00')
  await page.goto('/auth/register')
  await audit(page)
  await page.getByRole('link', { name: 'Sign in', exact: true }).click()
  await audit(page)
  await page.keyboard.press('Tab') // Keyboard remains usable before authenticating.
  await login(page, alice)
  for (const path of [
    '/dashboard',
    '/accounts',
    `/accounts/${alice.accountId}`,
    '/transfers',
    '/payments',
    `/payments/${paymentId}`,
  ]) {
    await go(page, path)
    await audit(page)
  }
  await go(page, '/accounts')
  await page.getByRole('button', { name: 'Create account', exact: true }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await audit(page)
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Create account', exact: true })).toBeFocused()
  if (testInfo.project.use.hasTouch) {
    await page.getByRole('button', { name: 'Open navigation' }).tap()
    const dialog = page.getByRole('dialog', { name: 'Customer navigation' })
    await expect(dialog).toBeVisible()
    await audit(page)
    for (let i = 0; i < 8; i++) {
      await page.keyboard.press('Tab')
      expect(await dialog.evaluate((el) => el.contains(document.activeElement))).toBe(true)
    }
    await dialog.getByRole('link', { name: 'Transfers', exact: true }).tap()
    await expect(dialog).toHaveCount(0)
    await expect(page.getByRole('heading', { name: 'Transfers', exact: true })).toBeVisible()
  }
  await page.getByRole('button', { name: 'My profile' }).click()
  await audit(page)
  await expect(page.getByRole('menuitem', { name: 'Sign out' })).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('button', { name: 'My profile' })).toBeFocused()
  await reviewTransfer(page, alice, bob.accountId, '1.23')
  await audit(page)
  await page.getByRole('button', { name: 'Edit details' }).click()
  await expect(page.getByRole('heading', { level: 1 })).toBeFocused()
  await logout(page)
  await login(page, { email: fixture.adminEmail, password: fixture.adminPassword })
  for (const path of ['/admin/dashboard', '/admin/funding', `/admin/payments/${paymentId}`]) {
    await go(page, path)
    await audit(page)
  }
  await reviewFunding(page, alice.accountId, '1.23')
  await audit(page)
  await page.getByRole('button', { name: 'Edit funding details' }).click()
  await expect(page.getByRole('heading', { level: 1 })).toBeFocused()
})

test('authenticated 200 percent text and 400 percent equivalent viewport reflow', async ({
  page,
  request,
}) => {
  const alice = await register(request)
  await fund(request, alice.accountId, '10.00')
  await page.goto('/auth/login')
  await login(page, alice)
  await page.setViewportSize({ width: 1280, height: 900 })
  await page.evaluate(() => {
    document.documentElement.style.fontSize = '200%'
  })
  for (const path of ['/dashboard', '/accounts', '/transfers', '/payments']) {
    await go(page, path)
    await reflow(page)
  }
  await page.evaluate(() => {
    document.documentElement.style.fontSize = ''
  })
  await page.setViewportSize({ width: 320, height: 900 })
  for (const path of [
    '/dashboard',
    '/accounts',
    `/accounts/${alice.accountId}`,
    '/transfers',
    '/payments',
  ]) {
    await go(page, path)
    await reflow(page)
  }
  await logout(page)
  await login(page, { email: fixture.adminEmail, password: fixture.adminPassword })
  for (const path of ['/admin/dashboard', '/admin/funding']) {
    await go(page, path)
    await reflow(page)
  }
})
