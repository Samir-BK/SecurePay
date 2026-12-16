import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ThemeProvider } from '@mui/material/styles'
import { AxiosError } from 'axios'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import App from '@/App'
import { FundingProvider } from '@/context/FundingProvider'
import { AuthContext } from '@/context/auth-context'
import { adminApi } from '@/api/admin'
import { accountsApi } from '@/api/accounts'
import { adminKeys } from '@/config/admin-keys'
import { historyKeys } from '@/config/history-keys'
import { fundingPayment, fundingPayload } from '@/test/funding'
import { payment } from '@/test/payments'
import { setViewport } from '@/test/viewport'
import { theme } from '@/theme/theme'
import type { User } from '@/schemas/auth'
vi.mock('@/api/admin', async (original) => ({
  ...(await original<typeof import('@/api/admin')>()),
  adminApi: { status: vi.fn(), fund: vi.fn(), get: vi.fn() },
}))
vi.mock('@/api/accounts', () => ({ accountsApi: { list: vi.fn() } }))
const owner: User = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'Ada',
  lastName: 'Admin',
  email: 'admin@example.test',
  role: 'ADMIN',
  status: 'ACTIVE',
  createdAt: fundingPayment.createdAt,
}
function setup(path = '/admin/funding', initial: User | null = owner) {
  const cache = new QueryClient()
  let user = initial
  const tree = () => (
    <ThemeProvider theme={theme}>
      <QueryClientProvider client={cache}>
        <AuthContext.Provider
          value={{ user, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
        >
          <FundingProvider>
            <MemoryRouter initialEntries={[path]}>
              <App />
            </MemoryRouter>
          </FundingProvider>
        </AuthContext.Provider>
      </QueryClientProvider>
    </ThemeProvider>
  )
  const view = render(tree())
  return {
    cache,
    ...view,
    session: (next: User | null) => {
      user = next
      view.rerender(tree())
    },
  }
}
async function details(amount = '12.34', destination = fundingPayload.destinationAccountId) {
  const browser = userEvent.setup()
  await browser.type(await screen.findByLabelText(/^Destination customer account ID/), destination)
  await browser.type(screen.getByLabelText(/^Simulated amount/), amount)
  return browser
}
function denied(status: number) {
  return new AxiosError('PRIVATE SERVER DETAIL', '', undefined, undefined, {
    status,
    data: { message: 'SECRET' },
    statusText: '',
    headers: {},
    config: {} as never,
  })
}
beforeEach(() => {
  sessionStorage.clear()
  vi.resetAllMocks()
  setViewport(1280)
  vi.mocked(adminApi.status).mockResolvedValue({
    status: 'UP',
    message: 'Administrator access granted',
  })
  vi.mocked(adminApi.fund).mockResolvedValue({ payment: fundingPayment, replayed: false })
  vi.mocked(adminApi.get).mockResolvedValue(fundingPayment)
  vi.mocked(accountsApi.list).mockResolvedValue([])
})
afterEach(() => sessionStorage.clear())
describe('administrator dashboard and funding', () => {
  it.each(['/admin/dashboard', '/admin/funding', `/admin/payments/${payment.id}`])(
    'redirects guest %s to login',
    async (path) => {
      setup(path, null)
      expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeVisible()
      expect(adminApi.status).not.toHaveBeenCalled()
      expect(adminApi.get).not.toHaveBeenCalled()
      expect(adminApi.fund).not.toHaveBeenCalled()
    },
  )
  it.each(['/admin/dashboard', '/admin/funding', `/admin/payments/${payment.id}`])(
    'rejects customer access to %s',
    async (path) => {
      setup(path, { ...owner, role: 'CUSTOMER' })
      expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeVisible()
      expect(adminApi.status).not.toHaveBeenCalled()
      expect(adminApi.get).not.toHaveBeenCalled()
      expect(adminApi.fund).not.toHaveBeenCalled()
    },
  )
  it('shows real administrator access and identity without platform statistics', async () => {
    setup('/admin/dashboard')
    expect(
      await screen.findByText('Administrator access granted. The status endpoint returned UP.'),
    ).toBeVisible()
    expect(screen.getByText('Welcome, Ada Admin.')).toBeVisible()
    expect(screen.getByText(owner.email)).toBeVisible()
    expect(screen.getByText(/Platform-wide statistics are not provided/)).toBeVisible()
    expect(screen.getByRole('link', { name: 'Open simulated funding' })).toBeVisible()
    expect(screen.queryByText('Total users')).not.toBeInTheDocument()
    expect(screen.queryByText('Total platform balance')).not.toBeInTheDocument()
  })
  it('refreshes administrator access manually without inventing account data', async () => {
    setup('/admin/dashboard')
    const browser = userEvent.setup()
    await screen.findByText('Administrator access granted. The status endpoint returned UP.')
    await browser.click(screen.getByRole('button', { name: 'Refresh administrator access' }))
    await waitFor(() => expect(adminApi.status).toHaveBeenCalledTimes(2))
    expect(accountsApi.list).not.toHaveBeenCalled()
  })
  it('validates payment lookup and opens administrator payment details', async () => {
    setup('/admin/dashboard')
    const browser = userEvent.setup()
    await browser.click(await screen.findByRole('button', { name: 'Inspect payment' }))
    expect(adminApi.get).not.toHaveBeenCalled()
    await browser.type(screen.getByLabelText(/^Payment ID/), payment.id)
    await browser.click(screen.getByRole('button', { name: 'Inspect payment' }))
    expect(
      await screen.findByRole('heading', { name: 'Administrator payment details' }),
    ).toBeVisible()
    expect(await screen.findByText(payment.id)).toBeVisible()
  })
  it('reviews without posting, permits edits and confirms only once', async () => {
    setup()
    const browser = await details()
    expect(screen.getByText(/No real bank deposit/)).toBeVisible()
    await browser.click(screen.getByRole('button', { name: 'Review simulated funding' }))
    expect(await screen.findByRole('heading', { name: 'Review simulated funding' })).toHaveFocus()
    expect(adminApi.fund).not.toHaveBeenCalled()
    await browser.click(screen.getByRole('button', { name: 'Edit funding details' }))
    expect(screen.getByLabelText(/^Simulated amount/)).toHaveValue('12.34')
    await browser.click(screen.getByRole('button', { name: 'Review simulated funding' }))
    await browser.dblClick(screen.getByRole('button', { name: 'Confirm simulated funding' }))
    expect(await screen.findByLabelText('Status: Completed')).toBeVisible()
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
    expect(vi.mocked(adminApi.fund).mock.calls[0]?.[0]).toEqual(fundingPayload)
    expect(
      screen.getByRole('link', { name: 'View administrator payment details' }),
    ).toHaveAttribute('href', `/admin/payments/${payment.id}`)
  })
  it.each([
    ['0.001', fundingPayload.destinationAccountId, /positive EUR amount/],
    ['0', fundingPayload.destinationAccountId, /positive EUR amount/],
    ['12.34', '00012345678901234567', /valid customer account ID/],
  ])('rejects invalid funding details %s/%s', async (amount, destination, message) => {
    setup()
    const browser = await details(amount, destination)
    await browser.click(screen.getByRole('button', { name: 'Review simulated funding' }))
    expect(await screen.findByText(message)).toBeVisible()
    expect(adminApi.fund).not.toHaveBeenCalled()
  })
  it('preserves the database maximum through review and submission', async () => {
    vi.mocked(adminApi.fund).mockResolvedValue({
      payment: { ...fundingPayment, amount: 9999999999999999999n },
      replayed: false,
    })
    setup()
    const browser = await details('99999999999999999.99')
    await browser.click(screen.getByRole('button', { name: 'Review simulated funding' }))
    expect(await screen.findByText('Simulated amount: €99,999,999,999,999,999.99')).toBeVisible()
    await browser.click(screen.getByRole('button', { name: 'Confirm simulated funding' }))
    expect(await screen.findByLabelText('Status: Completed')).toBeVisible()
    expect(vi.mocked(adminApi.fund).mock.calls[0]?.[0].amount).toBe('99999999999999999.99')
  })
  it('renders durable rejection safely', async () => {
    vi.mocked(adminApi.fund).mockResolvedValue({
      payment: {
        ...fundingPayment,
        status: 'REJECTED',
        failureCode: 'BALANCE_OVERFLOW',
        completedAt: null,
      },
      replayed: false,
    })
    setup()
    const browser = await details()
    await browser.click(screen.getByRole('button', { name: 'Review simulated funding' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm simulated funding' }))
    expect(await screen.findByText(/recipient account cannot accept this amount/)).toBeVisible()
    expect(screen.queryByRole('button', { name: 'Retry original funding' })).not.toBeInTheDocument()
  })
  it('keeps the original funding intent across uncertain retries', async () => {
    vi.mocked(adminApi.fund)
      .mockRejectedValueOnce(new AxiosError('PRIVATE'))
      .mockResolvedValue({ payment: fundingPayment, replayed: true })
    setup()
    const browser = await details()
    await browser.click(screen.getByRole('button', { name: 'Review simulated funding' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm simulated funding' }))
    expect(await screen.findByText(/customer may already have been credited/)).toBeVisible()
    expect(screen.queryByText('PRIVATE')).not.toBeInTheDocument()
    expect(
      screen.queryByRole('button', { name: 'Start new simulated funding' }),
    ).not.toBeInTheDocument()
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
    await browser.click(screen.getByRole('button', { name: 'Retry original funding' }))
    expect(await screen.findByText(/No duplicate funding was created/)).toBeVisible()
    expect(vi.mocked(adminApi.fund).mock.calls[0]).toEqual(vi.mocked(adminApi.fund).mock.calls[1])
  })
  it('keeps recovery warnings while inspecting a completed payment', async () => {
    vi.mocked(adminApi.fund).mockRejectedValue(
      new AxiosError('unavailable', '', undefined, undefined, {
        status: 503,
        data: '',
        statusText: '',
        headers: { location: `/api/admin/payments/${payment.id}` },
        config: {} as never,
      }),
    )
    setup()
    const browser = await details()
    await browser.click(screen.getByRole('button', { name: 'Review simulated funding' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm simulated funding' }))
    await browser.click(
      await screen.findByRole('link', { name: 'View administrator payment details' }),
    )
    await screen.findByText(payment.id)
    expect(sessionStorage.getItem('securepay.funding.unresolved')).toBe('1')
    await browser.click(screen.getByRole('link', { name: 'Return to funding recovery' }))
    expect(await screen.findByText(/customer may already have been credited/)).toBeVisible()
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
  })
  it('checks pending funding without a second financial POST', async () => {
    vi.mocked(adminApi.fund).mockResolvedValue({
      payment: { ...fundingPayment, status: 'PENDING', completedAt: null },
      replayed: false,
    })
    setup()
    const browser = await details()
    await browser.click(screen.getByRole('button', { name: 'Review simulated funding' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm simulated funding' }))
    await browser.click(await screen.findByRole('button', { name: 'Check funding status' }))
    expect(await screen.findByLabelText('Status: Completed')).toBeVisible()
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
  })
  it.each([403, 404])(
    'handles administrator detail authorization/missing error %s',
    async (status) => {
      vi.mocked(adminApi.get).mockRejectedValue(denied(status))
      setup(`/admin/payments/${payment.id}`)
      expect(await screen.findByRole('alert')).toHaveTextContent(
        status === 403 ? 'Administrator access required' : 'Payment unavailable',
      )
      expect(screen.queryByText(/PRIVATE|SECRET/)).not.toBeInTheDocument()
      expect(screen.queryByText(payment.id)).not.toBeInTheDocument()
      expect(adminApi.get).toHaveBeenCalledTimes(1)
    },
  )
  it('rejects invalid administrator payment UUIDs locally', async () => {
    setup('/admin/payments/not-an-id')
    expect(await screen.findByText('Payment unavailable')).toBeVisible()
    expect(adminApi.get).not.toHaveBeenCalled()
  })
  it('keeps administrator and customer payment caches separate', async () => {
    const { cache } = setup(`/admin/payments/${payment.id}`)
    cache.setQueryData(historyKeys.payment(owner.id, payment.id), { ...payment, amount: 1n })
    expect(await screen.findByText(/Simulated funding · €12.34/)).toBeVisible()
    expect(cache.getQueryData(adminKeys.payment(owner.id, payment.id))).toMatchObject({
      amount: 1234n,
    })
    expect(cache.getQueryData(historyKeys.payment(owner.id, payment.id))).toMatchObject({
      amount: 1n,
    })
  })
  it('does not display another administrator cached payment during a session change', async () => {
    vi.mocked(adminApi.get)
      .mockResolvedValueOnce(fundingPayment)
      .mockReturnValue(new Promise(() => {}))
    const view = setup(`/admin/payments/${payment.id}`)
    await screen.findByText(payment.id)
    view.session({ ...owner, id: payment.destinationAccountId })
    expect(await screen.findByText('Loading administrator payment…')).toBeVisible()
    expect(screen.queryByText(payment.id)).not.toBeInTheDocument()
  })
  it('renders funding on a small screen', async () => {
    setViewport(375)
    setup()
    expect(await screen.findByLabelText(/^Destination customer account ID/)).toBeVisible()
    expect(screen.getByRole('button', { name: 'Open navigation' })).toBeVisible()
  })
})
