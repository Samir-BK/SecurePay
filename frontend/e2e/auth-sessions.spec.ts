import { test, expect } from '@playwright/test'
import { register, login } from './helpers.ts'

test('cookie session restoration, rotation and server logout', async ({ page, request }) => {
  const actor = await register(request)
  await page.goto('/auth/login')
  await login(page, actor)
  await expect(page.getByRole('heading', { name: 'Dashboard', exact: true })).toBeVisible()
  await page.reload()
  await expect(page.getByRole('heading', { name: 'Dashboard', exact: true })).toBeVisible()
  const cookies = await page.context().cookies()
  const refresh = cookies.find((cookie) => cookie.name === 'securepay_refresh')
  expect(refresh?.httpOnly).toBe(true)
  expect(refresh?.sameSite).toBe('Strict')
  // Browser transport renews without exposing the cookie to JavaScript.
  const outcomes = await page.evaluate(async () => {
    const csrf = (await fetch('/api/auth/csrf').then((response) => response.json())) as {
      token: string
    }
    const renewed = await fetch('/api/auth/refresh', {
      method: 'POST',
      headers: { 'X-CSRF-TOKEN': csrf.token },
    })
    const loggedOut = await fetch('/api/auth/logout', {
      method: 'POST',
      headers: { 'X-CSRF-TOKEN': csrf.token },
    })
    return [renewed.status, loggedOut.status, document.cookie.includes('securepay_refresh')]
  })
  expect(outcomes).toEqual([200, 204, false])
  await page.reload()
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible()
})

test('automatic renewal and concurrent tab restoration preserve the same session', async ({
  page,
  request,
}) => {
  const actor = await register(request)
  await page.clock.install()
  await page.goto('/auth/login')
  await login(page, actor)
  const renewed = page.waitForResponse(
    (response) => response.url().endsWith('/api/auth/refresh') && response.status() === 200,
  )
  await page.clock.fastForward(31000)
  await renewed
  await expect(page.getByRole('button', { name: 'My profile' })).toBeVisible()
  await page.clock.setSystemTime(new Date())
  const other = await page.context().newPage()
  await Promise.all([page.reload(), other.goto('/dashboard')])
  for (const tab of [page, other]) {
    await expect(tab.getByRole('button', { name: 'My profile' })).toBeVisible()
    const stored = await tab.evaluate(() => ({
      local: Object.keys(localStorage),
      session: Object.keys(sessionStorage),
    }))
    expect(stored).toEqual({ local: [], session: [] })
  }
  await other.close()
})
