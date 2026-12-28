import { randomUUID } from 'node:crypto'
import { test, expect } from '@playwright/test'
import type { APIRequestContext, Page } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'
import { fixture } from './environment.ts'
import { actor, fund, stage, id, docker, ownContainer, csrfHeaders } from './helpers.ts'

async function login(
  page: Page,
  who = { email: fixture.adminEmail, password: fixture.adminPassword },
) {
  await page.getByLabel(/^Email/).fill(who.email)
  await page.getByLabel(/^Password/).fill(who.password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page.getByRole('button', { name: 'My profile' })).toBeVisible()
}
async function logout(page: Page) {
  await page.getByRole('button', { name: 'My profile' }).click()
  await page.getByRole('menuitem', { name: 'Sign out' }).click()
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible()
}
async function go(page: Page, path: string) {
  await page.evaluate((path) => {
    history.pushState(null, '', path)
    window.dispatchEvent(new PopStateEvent('popstate'))
  }, path)
  await expect(
    page
      .locator('[role="status"]:not([aria-label="Payment progress"])')
      .filter({ hasText: /Loading|Preparing|Checking/ }),
  ).toHaveCount(0)
}
async function navigation(page: Page, name: string) {
  const link = page.getByRole('link', { name, exact: true })
  if (!(await link.isVisible())) await page.getByRole('button', { name: 'Open navigation' }).click()
  await link.click()
}
function scalar(query: string) {
  const container = `${fixture.project}-financial`
  ownContainer(container)
  return docker(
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
    query,
  )
}
async function highRisk(request: APIRequestContext) {
  const sender = await actor(request),
    recipient = await actor(request)
  await fund(request, sender.id, '1000.00')
  const response = await request.post('/api/payments/transfers', {
    headers: { Authorization: `Bearer ${sender.token}`, 'Idempotency-Key': randomUUID() },
    data: { sourceAccountId: sender.id, destinationAccountId: recipient.id, amount: '1000.00' },
  })
  expect(response.status()).toBe(201)
  const payment = id.parse(((await response.json()) as { id: unknown }).id)
  await expect.poll(() => stage(payment), { timeout: 40000 }).toBe('REVIEW_REQUIRED')
  const review = id.parse(scalar(`SELECT id FROM fraud_reviews WHERE payment_id='${payment}'`))
  return { sender, recipient, payment, review }
}
async function adminToken(request: APIRequestContext) {
  const result = await request.post('/api/auth/login', {
    headers: await csrfHeaders(request),
    data: { email: fixture.adminEmail, password: fixture.adminPassword },
  })
  expect(result.status()).toBe(200)
  return ((await result.json()) as { accessToken: string }).accessToken
}
async function audit(page: Page) {
  for (const button of await page.getByRole('button', { name: /^Refresh/ }).all())
    await expect(button).toBeEnabled()
  await page.evaluate(async () => {
    await Promise.all(
      document
        .getAnimations()
        .filter((a) => a.effect?.getTiming().iterations !== Infinity)
        .map((a) => a.finished.catch(() => undefined)),
    )
  })
  const result = await new AxeBuilder({ page })
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa', 'best-practice'])
    .analyze()
  expect(
    result.violations.map((v) => ({
      id: v.id,
      nodes: v.nodes.map((n) => ({ target: n.target, summary: n.failureSummary })),
    })),
  ).toEqual([])
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= document.documentElement.clientWidth + 1,
    ),
  ).toBe(true)
}
async function openDecision(page: Page, action: 'approval' | 'rejection', reason: string) {
  await page
    .getByRole('button', {
      name: action === 'approval' ? 'Approve review' : 'Reject review',
      exact: true,
    })
    .click()
  await expect(page.getByLabel('Decision justification')).toBeFocused()
  await page.getByLabel('Decision justification').fill(reason)
}

test('real review approval updates the customer lifecycle and owned financial reads', async ({
  page,
  browser,
  request,
}) => {
  const data = await highRisk(request)
  const customer = await browser.newContext({ baseURL: fixture.baseURL })
  const customerPage = await customer.newPage()
  try {
    await customerPage.goto('/auth/login')
    await login(customerPage, data.sender)
    await go(customerPage, `/payments/${data.payment}`)
    await expect(customerPage.getByLabel('Status: Under review')).toBeVisible()
    const response = await request.get(`/api/payments/${data.payment}`, {
      headers: { Authorization: `Bearer ${data.sender.token}` },
    })
    expect(Object.keys((await response.json()) as object).sort()).toEqual(
      [
        'id',
        'type',
        'sourceAccountId',
        'destinationAccountId',
        'amount',
        'currency',
        'status',
        'failureCode',
        'createdAt',
        'completedAt',
        'lifecycleStatus',
      ].sort(),
    )
    expect(
      (
        await request.get(`/api/admin/fraud-reviews/${data.review}`, {
          headers: { Authorization: `Bearer ${data.sender.token}` },
        })
      ).status(),
    ).toBe(403)
    await go(customerPage, '/admin/fraud-reviews')
    await expect(
      customerPage.getByRole('heading', { name: 'Dashboard', exact: true }),
    ).toBeVisible()
    await go(customerPage, `/payments/${data.payment}`)
    await page.goto('/auth/login')
    await login(page)
    await navigation(page, 'Fraud reviews')
    await page.getByRole('link', { name: `Investigate review ${data.review}` }).click()
    await expect(page.getByText('Model version: 1.0.0')).toBeVisible()
    await expect(page.getByText('Decision threshold: 25%')).toBeVisible()
    await audit(page)
    await page.getByRole('button', { name: 'Approve review', exact: true }).click()
    await page.getByRole('button', { name: 'Confirm approval' }).click()
    await expect(page.getByText('Justification is required')).toBeVisible()
    await expect(page.getByLabel('Decision justification')).toBeFocused()
    await audit(page)
    await page.getByLabel('Decision justification').fill('Browser approved after investigation')
    const requests: string[] = []
    await page.route(`**/api/admin/fraud-reviews/${data.review}/approve`, async (route) => {
      requests.push(route.request().postData() ?? '')
      await route.continue()
    })
    await page.getByRole('button', { name: 'Confirm approval' }).evaluate((el) => {
      ;(el as HTMLButtonElement).click()
      ;(el as HTMLButtonElement).click()
    })
    await expect(page.getByText(/Review decision recorded: APPROVED/)).toBeVisible()
    expect(requests).toHaveLength(1)
    await expect(
      page.getByRole('status').filter({ hasText: /Review decision recorded: APPROVED/ }),
    ).toBeFocused()
    await expect(customerPage.getByLabel('Status: Completed')).toBeVisible({ timeout: 20000 })
    await go(customerPage, '/accounts')
    await expect(customerPage.getByText('€0.00', { exact: true })).toBeVisible()
    await go(customerPage, `/accounts/${data.sender.id}`)
    await expect(
      customerPage.getByRole('link', { name: `View payment details ${data.payment}`, exact: true }),
    ).toBeVisible()
    expect(scalar(`SELECT count(*) FROM ledger_journals WHERE payment_id='${data.payment}'`)).toBe(
      '1',
    )
    await expect(page.getByText('Outcome: Review required')).toBeVisible()
    await audit(customerPage)
  } finally {
    await customer.close()
  }
})

test('real review rejection and correlated immutable audit history remain private to admins', async ({
  page,
  request,
}) => {
  const data = await highRisk(request),
    reason = `Private browser rejection ${randomUUID()}`
  await page.goto('/auth/login')
  await login(page)
  await go(page, `/admin/fraud-reviews/${data.review}`)
  await openDecision(page, 'rejection', reason)
  await page.getByRole('button', { name: 'Confirm rejection' }).click()
  await expect(page.getByText(/Review decision recorded: REJECTED/)).toBeVisible()
  await page.getByRole('link', { name: 'View correlated audit history' }).click()
  await expect(page.getByText('REVIEW REJECTED', { exact: true })).toBeVisible()
  await expect(page.getByText(`Justification: ${reason}`)).toBeVisible()
  await audit(page)
  const details = await request.get(`/api/admin/fraud-reviews/${data.review}`, {
    headers: { Authorization: `Bearer ${await adminToken(request)}` },
  })
  const model = ((await details.json()) as { assessment: { resultEventId: string } }).assessment
  await page.getByText('Technical details').first().click()
  await expect(
    page.getByText(`Source event ID: ${model.resultEventId}`, { exact: true }).first(),
  ).toBeVisible()
  await logout(page)
  await login(page, data.sender)
  await go(page, `/payments/${data.payment}`)
  await expect(page.getByLabel('Status: Unsuccessful')).toBeVisible()
  await expect(page.getByText(reason)).toHaveCount(0)
  await expect(page.getByText(/Fraud probability|Model version|Decision threshold/)).toHaveCount(0)
  expect(scalar(`SELECT count(*) FROM ledger_journals WHERE payment_id='${data.payment}'`)).toBe(
    '0',
  )
})

test('two browser administrators cannot make conflicting irreversible decisions', async ({
  page,
  browser,
  request,
}) => {
  if (!fixture.secondAdminEmail || !fixture.secondAdminPassword)
    throw new Error('Use the --phase8 runner')
  const data = await highRisk(request)
  const other = await browser.newContext({ baseURL: fixture.baseURL })
  const otherPage = await other.newPage()
  try {
    await page.goto('/auth/login')
    await login(page)
    await go(page, `/admin/fraud-reviews/${data.review}`)
    await otherPage.goto('/auth/login')
    await login(otherPage, {
      email: fixture.secondAdminEmail,
      password: fixture.secondAdminPassword,
    })
    await go(otherPage, `/admin/fraud-reviews/${data.review}`)
    await openDecision(page, 'approval', 'Concurrent browser approval')
    await openDecision(otherPage, 'rejection', 'Concurrent browser rejection')
    const left = page.waitForResponse((r) =>
      r.url().endsWith(`/fraud-reviews/${data.review}/approve`),
    )
    const right = otherPage.waitForResponse((r) =>
      r.url().endsWith(`/fraud-reviews/${data.review}/reject`),
    )
    await Promise.all([
      page.getByRole('button', { name: 'Confirm approval' }).click(),
      otherPage.getByRole('button', { name: 'Confirm rejection' }).click(),
    ])
    const responses = await Promise.all([left, right])
    expect(responses.map((r) => r.status()).sort()).toEqual([200, 409])
    await expect(
      (responses[0]?.status() === 409 ? page : otherPage).getByText(/Decision conflict/),
    ).toBeVisible()
    expect(scalar(`SELECT count(*) FROM audit_logs WHERE payment_id='${data.payment}'`)).toBe('2')
    expect(
      scalar(`SELECT count(*) FROM fraud_review_executions WHERE payment_id='${data.payment}'`),
    ).toBe('1')
  } finally {
    await other.close()
  }
})

test('uncertain admin decision preserves the original tuple through history and session switching', async ({
  page,
  request,
}) => {
  if (!fixture.secondAdminEmail || !fixture.secondAdminPassword)
    throw new Error('Use the --phase8 runner')
  const data = await highRisk(request),
    reason = 'Original uncertain browser approval'
  const bodies: string[] = []
  await page.goto('/auth/login')
  await login(page)
  await go(page, `/admin/fraud-reviews/${data.review}`)
  await page.route(`**/api/admin/fraud-reviews/${data.review}/approve`, async (route) => {
    bodies.push(route.request().postData() ?? '')
    if (bodies.length === 1) {
      const result = await route.fetch()
      expect(result.status()).toBe(200)
      await route.abort('failed')
    } else await route.continue()
  })
  await openDecision(page, 'approval', reason)
  await page.getByRole('button', { name: 'Confirm approval' }).click()
  await expect(page.getByText(/Decision outcome uncertain/)).toBeVisible()
  await page.getByRole('button', { name: 'Refresh investigation' }).click()
  await expect(page.getByText(/Decision outcome uncertain/)).toBeVisible()
  await page.getByRole('link', { name: 'View correlated audit history' }).click()
  await page.getByRole('link', { name: 'Investigate review', exact: true }).first().click()
  await expect(page.getByText(/Decision outcome uncertain/)).toBeVisible()
  await logout(page)
  await login(page, { email: fixture.secondAdminEmail, password: fixture.secondAdminPassword })
  await go(page, `/admin/fraud-reviews/${data.review}`)
  await expect(page.getByRole('button', { name: 'Retry original decision' })).toHaveCount(0)
  await expect(page.getByText(/Decision outcome uncertain/)).toHaveCount(0)
  await logout(page)
  await login(page)
  await go(page, `/admin/fraud-reviews/${data.review}`)
  await page.getByRole('button', { name: 'Retry original decision' }).click()
  await expect(page.getByText(/Review decision recorded: APPROVED/)).toBeVisible()
  expect(bodies).toHaveLength(2)
  expect(bodies[0]).toBe(bodies[1])
  expect(scalar(`SELECT count(*) FROM ledger_journals WHERE payment_id='${data.payment}'`)).toBe(
    '1',
  )
  expect(scalar(`SELECT count(*) FROM audit_logs WHERE payment_id='${data.payment}'`)).toBe('2')
})

test('uncertain customer history does not clear original recovery after real admin approval', async ({
  page,
  request,
}) => {
  const sender = await actor(request),
    recipient = await actor(request)
  await fund(request, sender.id, '1000.00')
  let payment = ''
  await page.goto('/auth/login')
  await login(page, sender)
  await go(page, '/transfers')
  await page.getByRole('combobox', { name: /Source account/ }).click()
  await page.getByRole('option', { name: new RegExp(sender.accountNumber) }).click()
  await page.getByLabel(/^Recipient account ID/).fill(recipient.id)
  await page.getByLabel(/^Amount/).fill('1000.00')
  await page.getByRole('button', { name: 'Review transfer', exact: true }).click()
  const attempts: { body: string | null; key: string | undefined }[] = []
  await page.route('**/api/payments/transfers', async (route) => {
    attempts.push({
      body: route.request().postData(),
      key: route.request().headers()['idempotency-key'],
    })
    const accepted = await route.fetch()
    expect(accepted.status()).toBe(201)
    payment = id.parse(((await accepted.json()) as { id: unknown }).id)
    await route.fulfill({
      status: 503,
      headers: { 'Content-Type': 'application/json', Location: `/api/payments/${payment}` },
      body: JSON.stringify({ message: 'Test transport lost the accepted response' }),
    })
  })
  await page.getByRole('button', { name: 'Confirm transfer', exact: true }).click()
  await expect(page.getByText(/Money may already have moved/)).toBeVisible()
  await expect.poll(() => stage(payment), { timeout: 40000 }).toBe('REVIEW_REQUIRED')
  const review = id.parse(scalar(`SELECT id FROM fraud_reviews WHERE payment_id='${payment}'`))
  const result = await request.post(`/api/admin/fraud-reviews/${review}/approve`, {
    headers: { Authorization: `Bearer ${await adminToken(request)}` },
    data: { justification: 'Approve original uncertain customer intent' },
  })
  expect(result.status()).toBe(200)
  await page.getByRole('link', { name: 'View payment history', exact: true }).click()
  await page.getByRole('link', { name: `View payment details ${payment}` }).click()
  await expect(page.getByRole('heading', { name: 'Payment details', exact: true })).toBeVisible()
  await expect(page.getByLabel('Status: Completed')).toBeVisible()
  await expect(page.getByText(/Viewing history does not clear/)).toBeVisible()
  expect(await page.evaluate(() => sessionStorage.getItem('securepay.transfer.unresolved'))).toBe(
    '1',
  )
  await page.getByRole('link', { name: 'Return to transfer recovery' }).click()
  await expect(page.getByText(/Money may already have moved/)).toBeVisible()
  await page.getByRole('button', { name: 'Check payment status' }).click()
  await expect(page.getByText('Transfer completed.', { exact: false })).toBeVisible()
  expect(attempts).toHaveLength(1)
  expect(scalar(`SELECT count(*) FROM ledger_journals WHERE payment_id='${payment}'`)).toBe('1')
})

test('review queue filters pagination audit correlation keyboard contrast and responsive reflow', async ({
  page,
  request,
}) => {
  const data = await highRisk(request)
  await page.goto('/auth/login')
  await login(page)
  await navigation(page, 'Fraud reviews')
  await expect(page.getByRole('list', { name: 'Fraud reviews' })).toBeVisible()
  await audit(page)
  await page.getByRole('combobox', { name: 'Rows per page' }).click()
  await page.getByRole('option', { name: '10', exact: true }).click()
  await page.getByRole('button', { name: 'Next page' }).click()
  await expect(page.getByText(/Page 2 of/)).toBeVisible()
  await page.getByRole('button', { name: 'First page' }).click()
  await page.getByLabel('Payment ID', { exact: true }).fill('not-a-uuid')
  await page.getByRole('button', { name: 'Apply filters' }).click()
  await expect(page.getByText('Enter a valid UUID')).toBeVisible()
  await page.getByLabel('Payment ID', { exact: true }).fill(data.payment)
  await page.getByRole('button', { name: 'Apply filters' }).click()
  await expect(page.getByRole('link', { name: `Investigate review ${data.review}` })).toBeVisible()
  await expect(page.getByRole('list', { name: 'Fraud reviews' }).getByRole('listitem')).toHaveCount(
    1,
  )
  await page.getByRole('link', { name: `Investigate review ${data.review}` }).click()
  await audit(page)
  await page.getByRole('button', { name: 'Reject review', exact: true }).click()
  await expect(page.getByLabel('Decision justification')).toBeFocused()
  await page.keyboard.press('Tab')
  expect(await page.getByRole('dialog').evaluate((el) => el.contains(document.activeElement))).toBe(
    true,
  )
  await page.keyboard.press('Escape')
  await expect(page.getByRole('button', { name: 'Reject review', exact: true })).toBeFocused()
  await page.getByRole('link', { name: 'View correlated audit history' }).click()
  await expect(page.getByText('REVIEW CREATED', { exact: true })).toBeVisible()
  await audit(page)
})
