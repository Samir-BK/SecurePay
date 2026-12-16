import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ThemeProvider } from '@mui/material/styles'
import axe from 'axe-core'
import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import App from '@/App'
import { accountsApi } from '@/api/accounts'
import { paymentsApi } from '@/api/payments'
import { transactionsApi } from '@/api/transactions'
import { adminApi } from '@/api/admin'
import { AuthContext } from '@/context/auth-context'
import { TransferProvider } from '@/context/TransferProvider'
import { FundingProvider } from '@/context/FundingProvider'
import { theme } from '@/theme/theme'
import { setViewport } from '@/test/viewport'
import { account } from '@/test/accounts'
import { payment } from '@/test/payments'
import { fundingPayment } from '@/test/funding'
import { historyPage, transaction } from '@/test/history'
vi.mock('@/api/accounts', () => ({ accountsApi: { list: vi.fn(), get: vi.fn(), create: vi.fn() } }))
vi.mock('@/api/payments', async (original) => ({
  ...(await original<typeof import('@/api/payments')>()),
  paymentsApi: { list: vi.fn(), get: vi.fn(), transfer: vi.fn() },
}))
vi.mock('@/api/transactions', () => ({ transactionsApi: { list: vi.fn() } }))
vi.mock('@/api/admin', async (original) => ({
  ...(await original<typeof import('@/api/admin')>()),
  adminApi: { status: vi.fn(), get: vi.fn(), fund: vi.fn() },
}))
const owner = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'A'.repeat(100),
  lastName: 'B'.repeat(100),
  email: 'customer@example.test',
  role: 'CUSTOMER' as const,
  status: 'ACTIVE' as const,
  createdAt: payment.createdAt,
}
function setup(path: string) {
  const cache = new QueryClient()
  const user = path.startsWith('/auth')
    ? null
    : { ...owner, role: path.startsWith('/admin') ? ('ADMIN' as const) : ('CUSTOMER' as const) }
  return render(
    <ThemeProvider theme={theme}>
      <QueryClientProvider client={cache}>
        <AuthContext.Provider
          value={{ user, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
        >
          <TransferProvider>
            <FundingProvider>
              <MemoryRouter initialEntries={[path]}>
                <App />
              </MemoryRouter>
            </FundingProvider>
          </TransferProvider>
        </AuthContext.Provider>
      </QueryClientProvider>
    </ThemeProvider>,
  )
}
async function audit() {
  const result = await axe.run(document.body, {
    runOnly: {
      type: 'tag',
      values: ['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa', 'best-practice'],
    },
    rules: { 'color-contrast': { enabled: false } },
  })
  expect(result.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => n.target) }))).toEqual(
    [],
  )
}
beforeEach(() => {
  sessionStorage.clear()
  document.documentElement.lang = 'en'
  vi.mocked(accountsApi.list).mockResolvedValue([{ ...account, balance: 9999999999999999999n }])
  vi.mocked(accountsApi.get).mockResolvedValue(account)
  vi.mocked(paymentsApi.list).mockResolvedValue(historyPage([payment]))
  vi.mocked(paymentsApi.get).mockResolvedValue(payment)
  vi.mocked(transactionsApi.list).mockResolvedValue(historyPage([transaction]))
  vi.mocked(adminApi.status).mockResolvedValue({
    status: 'UP',
    message: 'Administrator access granted',
  })
  vi.mocked(adminApi.get).mockResolvedValue(fundingPayment)
})
afterEach(() => sessionStorage.clear())
describe.each([320, 768, 1440])('WCAG automated semantics at %s CSS px', (width) => {
  it.each([
    '/auth/login',
    '/auth/register',
    '/dashboard',
    '/accounts',
    `/accounts/${account.id}`,
    '/transfers',
    '/payments',
    `/payments/${payment.id}`,
    '/admin/dashboard',
    '/admin/funding',
    `/admin/payments/${payment.id}`,
  ])('audits %s', async (path) => {
    setViewport(width)
    setup(path)
    await screen.findByRole('heading', { level: 1 })
    await waitFor(() => expect(document.getElementById('page-title')).toBeInTheDocument())
    await audit()
  })
})
it('audits the profile menu while open', async () => {
  setViewport(1440)
  setup('/dashboard')
  await userEvent.setup().click(await screen.findByRole('button', { name: 'My profile' }))
  await screen.findByRole('menu')
  await audit()
})
it('audits the account confirmation dialog', async () => {
  setViewport(320)
  setup('/accounts')
  await userEvent.setup().click(await screen.findByRole('button', { name: 'Create account' }))
  await screen.findByRole('dialog')
  await audit()
})
it('audits mobile navigation while open', async () => {
  setViewport(320)
  setup('/dashboard')
  await userEvent.setup().click(await screen.findByRole('button', { name: 'Open navigation' }))
  await screen.findByRole('dialog')
  await audit()
})
it.each(['{Escape}', '{Tab}'])('restores profile-trigger focus after %s', async (key) => {
  setViewport(320)
  setup('/dashboard')
  const browser = userEvent.setup()
  const trigger = await screen.findByRole('button', { name: 'My profile' })
  await browser.click(trigger)
  await waitFor(() => expect(screen.getByRole('menuitem', { name: 'Sign out' })).toHaveFocus())
  await browser.keyboard(key)
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  expect(trigger).toHaveFocus()
})
it('audits announced form validation errors', async () => {
  setViewport(320)
  setup('/auth/login')
  const browser = userEvent.setup()
  await browser.click(await screen.findByRole('button', { name: 'Sign in' }))
  await screen.findByText('Email is required')
  expect(screen.getByLabelText(/^Email/)).toHaveFocus()
  expect(screen.getByLabelText(/^Email/)).toHaveAccessibleDescription('Email is required')
  await audit()
})
it.each(['transfer', 'funding'])(
  'audits %s review and restores focus when editing details',
  async (kind) => {
    setViewport(320)
    const funding = kind === 'funding'
    setup(funding ? '/admin/funding' : '/transfers')
    const browser = userEvent.setup()
    if (funding)
      await browser.type(
        await screen.findByLabelText(/^Destination customer account ID/),
        payment.destinationAccountId,
      )
    else {
      await browser.click(await screen.findByRole('combobox', { name: /Source account/ }))
      await browser.click(screen.getByRole('option', { name: new RegExp(account.accountNumber) }))
      await browser.type(
        screen.getByLabelText(/^Recipient account ID/),
        payment.destinationAccountId,
      )
    }
    await browser.type(screen.getByLabelText(funding ? /^Simulated amount/ : /^Amount/), '12.34')
    await browser.click(
      screen.getByRole('button', {
        name: funding ? 'Review simulated funding' : 'Review transfer',
      }),
    )
    expect(
      await screen.findByRole('heading', {
        name: funding ? 'Review simulated funding' : 'Review transfer',
      }),
    ).toHaveFocus()
    expect(document.querySelector('[aria-current="step"]')).toHaveTextContent('Review and confirm')
    await audit()
    await browser.click(
      screen.getByRole('button', { name: funding ? 'Edit funding details' : 'Edit details' }),
    )
    expect(screen.getByRole('heading', { level: 1 })).toHaveFocus()
    expect(paymentsApi.transfer).not.toHaveBeenCalled()
    expect(adminApi.fund).not.toHaveBeenCalled()
  },
)
