import { mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { chromium, test, expect } from '@playwright/test'
import { fixture } from './environment.ts'
import { fund, go, login, logout, register } from './helpers.ts'

test('native Chromium tab zoom at 200 and 400 percent for authenticated workspaces', async ({
  request,
}) => {
  const directory = await mkdtemp(join(tmpdir(), 'securepay-browser-zoom-'))
  const extension = join(directory, 'extension')
  await mkdir(extension)
  // A test-only extension controls native tab zoom in a brand-new temporary browser profile.
  // It has no network code, persistent credentials, or access to the developer's Chrome profile.
  await writeFile(
    join(extension, 'manifest.json'),
    JSON.stringify({
      manifest_version: 3,
      name: 'SecurePay isolated zoom test',
      version: '1.0',
      permissions: ['tabs'],
      background: { service_worker: 'worker.js' },
    }),
  )
  await writeFile(join(extension, 'worker.js'), 'chrome.runtime.onInstalled.addListener(() => {});')
  const context = await chromium.launchPersistentContext(join(directory, 'profile'), {
    channel: 'chromium',
    headless: true,
    baseURL: fixture.baseURL,
    viewport: { width: 1280, height: 900 },
    args: [`--disable-extensions-except=${extension}`, `--load-extension=${extension}`],
  })
  try {
    const worker = context.serviceWorkers()[0] ?? (await context.waitForEvent('serviceworker'))
    const page = await context.newPage()
    const alice = await register(request)
    const paymentId = await fund(request, alice.accountId, '10.00')
    await page.goto('/auth/login')
    await login(page, alice)
    const zoom = async (value: number) => {
      await worker.evaluate(
        async ({ origin, value }) => {
          const browser = globalThis as unknown as {
            chrome: {
              tabs: {
                query: (q: { url: string[] }) => Promise<{ id?: number }[]>
                setZoom: (id: number, value: number) => Promise<void>
              }
            }
          }
          const [tab] = await browser.chrome.tabs.query({ url: [origin + '/*'] })
          if (tab?.id === undefined) throw new Error('Isolated zoom tab missing')
          await browser.chrome.tabs.setZoom(tab.id, value)
        },
        { origin: fixture.baseURL, value },
      )
      await expect.poll(() => page.evaluate(() => window.innerWidth)).toBe(1280 / value)
    }
    for (const factor of [2, 4]) {
      await zoom(factor)
      for (const path of [
        '/dashboard',
        '/accounts',
        `/accounts/${alice.accountId}`,
        '/transfers',
        '/payments',
        `/payments/${paymentId}`,
      ]) {
        await go(page, path)
        await expect(
          page.locator('[role="status"]:not([aria-label="Payment progress"])'),
        ).toHaveCount(0)
        expect(
          await page.evaluate(
            () => document.documentElement.scrollWidth <= document.documentElement.clientWidth + 1,
          ),
        ).toBe(true)
      }
    }
    await zoom(1)
    await logout(page)
    await login(page, { email: fixture.adminEmail, password: fixture.adminPassword })
    for (const factor of [2, 4]) {
      await zoom(factor)
      for (const path of ['/admin/dashboard', '/admin/funding', `/admin/payments/${paymentId}`]) {
        await go(page, path)
        await expect(
          page.locator('[role="status"]:not([aria-label="Payment progress"])'),
        ).toHaveCount(0)
        expect(
          await page.evaluate(
            () => document.documentElement.scrollWidth <= document.documentElement.clientWidth + 1,
          ),
        ).toBe(true)
      }
    }
  } finally {
    await context.close()
    await rm(directory, { recursive: true, force: true })
  }
})
