import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ThemeProvider } from '@mui/material/styles'
import { AxiosError } from 'axios'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import App from '@/App'
import { AuthContext } from '@/context/auth-context'
import { TransferProvider } from '@/context/TransferProvider'
import { paymentsApi } from '@/api/payments'
import { transactionsApi } from '@/api/transactions'
import { accountsApi } from '@/api/accounts'
import { accountKeys } from '@/hooks/useAccounts'
import { historyKeys } from '@/config/history-keys'
import { historyPage, transaction } from '@/test/history'
import { payment, payload } from '@/test/payments'
import { account } from '@/test/accounts'
import { setViewport } from '@/test/viewport'
import { theme } from '@/theme/theme'
vi.mock('@/api/payments', async (original) => ({
  ...(await original<typeof import('@/api/payments')>()),
  paymentsApi: { list: vi.fn(), get: vi.fn(), transfer: vi.fn() },
}))
vi.mock('@/api/transactions', () => ({ transactionsApi: { list: vi.fn() } }))
vi.mock('@/api/accounts', () => ({ accountsApi: { list: vi.fn(), get: vi.fn() } }))
const owner = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'Ada',
  lastName: 'Test',
  email: 'ada@example.test',
  role: 'CUSTOMER' as const,
  status: 'ACTIVE' as const,
  createdAt: payment.createdAt,
}
function setup(path = '/payments') {
  const cache = new QueryClient()
  let user = owner
  const tree = () => (
    <ThemeProvider theme={theme}>
      <QueryClientProvider client={cache}>
        <AuthContext.Provider
          value={{ user, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
        >
          <TransferProvider>
            <MemoryRouter initialEntries={[path]}>
              <App />
            </MemoryRouter>
          </TransferProvider>
        </AuthContext.Provider>
      </QueryClientProvider>
    </ThemeProvider>
  )
  const view = render(tree())
  return {
    cache,
    ...view,
    session: (id: string) => {
      user = { ...owner, id }
      view.rerender(tree())
    },
  }
}
function denied(status: number) {
  return new AxiosError('PRIVATE', '', undefined, undefined, {
    status,
    statusText: '',
    data: { message: 'SECRET' },
    headers: {},
    config: {} as never,
  })
}
beforeEach(() => {
  vi.resetAllMocks()
  sessionStorage.clear()
  setViewport(1280)
  vi.mocked(paymentsApi.list).mockResolvedValue(historyPage([payment]))
  vi.mocked(paymentsApi.get).mockResolvedValue(payment)
  vi.mocked(transactionsApi.list).mockResolvedValue(historyPage([transaction]))
  vi.mocked(accountsApi.list).mockResolvedValue([account])
  vi.mocked(accountsApi.get).mockResolvedValue(account)
})
afterEach(() => sessionStorage.clear())
describe('payment and transaction history', () => {
  it.each([
    ['/payments', payment.id],
    [`/accounts/${account.id}`, transaction.paymentId],
  ])('includes visible payment-link wording in its accessible name on %s', async (path, id) => {
    setup(path)
    const link = await screen.findByRole('link', {
      name: `View payment details ${id}`,
    })
    expect(link).toHaveTextContent('View payment details')
    expect(link).toHaveAccessibleName(new RegExp(link.textContent.trim()))
    expect(link).toHaveAttribute('href', `/payments/${id}`)
  })

  it('distinguishes lifecycle statuses, funding, precise amounts and safe rejection reasons', async () => {
    vi.mocked(paymentsApi.list).mockResolvedValue(
      historyPage([
        { ...payment, amount: 9999999999999999999n },
        {
          ...payment,
          id: payload.destinationAccountId,
          type: 'SIMULATED_FUNDING',
          sourceAccountId: null,
        },
        { ...payment, id: account.id, status: 'PENDING', completedAt: null },
        {
          ...payment,
          id: owner.id,
          status: 'REJECTED',
          failureCode: 'PRIVATE_CODE',
          completedAt: null,
        },
      ]),
    )
    setup()
    expect(await screen.findByText(/€99,999,999,999,999,999.99/)).toBeVisible()
    expect(screen.getByText('Simulated funding source')).toBeVisible()
    expect(screen.getByLabelText('Status: Processing')).toBeVisible()
    expect(screen.getByLabelText('Status: Unsuccessful')).toBeVisible()
    expect(screen.getByText(/No completed financial transaction was posted/)).toBeVisible()
    expect(screen.queryByText('PRIVATE_CODE')).not.toBeInTheDocument()
  })
  it('uses server pagination and resets to page zero on size change', async () => {
    vi.mocked(paymentsApi.list).mockImplementation((page, size) =>
      Promise.resolve(
        historyPage(
          [{ ...payment, id: page === 0 ? payment.id : payload.destinationAccountId }],
          page,
          size,
          21n,
        ),
      ),
    )
    const { cache } = setup()
    const browser = userEvent.setup()
    await screen.findByText('Page 1 of 2 · 21 records')
    await browser.click(screen.getByRole('button', { name: 'Next page' }))
    expect(await screen.findByText('Page 2 of 2 · 21 records')).toBeVisible()
    expect(paymentsApi.list).toHaveBeenLastCalledWith(1, 20, expect.any(AbortSignal))
    await browser.click(screen.getByRole('combobox', { name: 'Rows per page' }))
    await browser.click(screen.getByRole('option', { name: '10' }))
    expect(await screen.findByText('Page 1 of 3 · 21 records')).toBeVisible()
    expect(paymentsApi.list).toHaveBeenLastCalledWith(0, 10, expect.any(AbortSignal))
    expect(cache.getQueryData(historyKeys.paymentPage(owner.id, 0, 10))).toBeDefined()
  })
  it('supports returning to the first page when a refreshed result set shrinks', async () => {
    vi.mocked(paymentsApi.list)
      .mockResolvedValueOnce(historyPage([payment], 0, 20, 21n))
      .mockResolvedValueOnce(historyPage([], 1, 20, 0n))
      .mockResolvedValue(historyPage([]))
    setup()
    const browser = userEvent.setup()
    await screen.findByText(payment.id)
    await browser.click(screen.getByRole('button', { name: 'Next page' }))
    expect(await screen.findByText('Page 2 (outside current results) · 0 records')).toBeVisible()
    await browser.click(screen.getByRole('button', { name: 'First page' }))
    expect(await screen.findByText('Page 1 of 1 · 0 records')).toBeVisible()
  })
  it('refreshes manually and renders a truthful empty state', async () => {
    vi.mocked(paymentsApi.list)
      .mockResolvedValueOnce(historyPage([payment]))
      .mockResolvedValue(historyPage([]))
    setup()
    const browser = userEvent.setup()
    await screen.findByText(payment.id)
    await browser.click(screen.getByRole('button', { name: 'Refresh payments' }))
    expect(await screen.findByText('No payments on this page')).toBeVisible()
    expect(screen.getByText(/empty page does not confirm/)).toBeVisible()
    expect(paymentsApi.list).toHaveBeenCalledTimes(2)
  })
  it('shows loading without inventing records', async () => {
    vi.mocked(paymentsApi.list).mockReturnValue(new Promise(() => {}))
    setup()
    expect(await screen.findByText('Loading payments…')).toBeVisible()
    expect(screen.queryByText(payment.id)).not.toBeInTheDocument()
  })
  it('opens payment details and keeps payment navigation active', async () => {
    setup()
    const browser = userEvent.setup()
    await browser.click(
      await screen.findByRole('link', { name: `View payment details ${payment.id}` }),
    )
    expect(await screen.findByRole('heading', { name: 'Payment details' })).toBeVisible()
    expect(await screen.findByText(payment.id)).toBeVisible()
    expect(screen.getByRole('link', { name: 'Payments', current: 'page' })).toBeVisible()
    await browser.click(screen.getByRole('button', { name: 'Refresh payment' }))
    await waitFor(() => expect(paymentsApi.get).toHaveBeenCalledTimes(2))
  })
  it.each([403, 404])('handles missing/non-owned payment error %s safely', async (status) => {
    vi.mocked(paymentsApi.get).mockRejectedValue(denied(status))
    setup(`/payments/${payment.id}`)
    expect(await screen.findByRole('alert')).toHaveTextContent(
      status === 404 ? 'History unavailable' : 'Access unavailable',
    )
    expect(screen.queryByText(payment.id)).not.toBeInTheDocument()
    expect(screen.queryByText(/PRIVATE|SECRET/)).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Try again' })).not.toBeInTheDocument()
    expect(paymentsApi.get).toHaveBeenCalledTimes(1)
  })
  it('rejects invalid payment IDs locally', async () => {
    setup('/payments/not-an-id')
    expect(await screen.findByText('Payment unavailable')).toBeVisible()
    expect(paymentsApi.get).not.toHaveBeenCalled()
  })
  it('shows exact credit/debit direction inside owned account details', async () => {
    vi.mocked(transactionsApi.list).mockResolvedValue(
      historyPage([
        transaction,
        {
          ...transaction,
          id: owner.id,
          side: 'CREDIT',
          type: 'SIMULATED_FUNDING',
          amount: 9999999999999999999n,
        },
      ]),
    )
    setup(`/accounts/${account.id}`)
    const section = await screen.findByRole('region', { name: 'Account transactions' })
    expect(await within(section).findByText('Outgoing · Debit')).toBeVisible()
    expect(within(section).getByText('Incoming · Credit')).toBeVisible()
    expect(within(section).getByText('−€12.34 · EUR')).toBeVisible()
    expect(within(section).getByText('+€99,999,999,999,999,999.99 · EUR')).toBeVisible()
    expect(within(section).getByText(/Completed ledger postings only/)).toBeVisible()
  })
  it('paginates transactions and refreshes the selected account page', async () => {
    vi.mocked(transactionsApi.list).mockImplementation((_id, page, size) =>
      Promise.resolve(historyPage([transaction], page, size, 21n)),
    )
    setup(`/accounts/${account.id}`)
    const browser = userEvent.setup()
    const section = await screen.findByRole('region', { name: 'Account transactions' })
    await within(section).findByText('Page 1 of 2 · 21 records')
    await browser.click(within(section).getByRole('button', { name: 'Next page' }))
    await within(section).findByText('Page 2 of 2 · 21 records')
    expect(transactionsApi.list).toHaveBeenLastCalledWith(
      account.id,
      1,
      20,
      expect.any(AbortSignal),
    )
    await browser.click(within(section).getByRole('button', { name: 'Refresh transactions' }))
    await waitFor(() => expect(transactionsApi.list).toHaveBeenCalledTimes(3))
  })
  it('does not request transactions when the parent account is unavailable', async () => {
    vi.mocked(accountsApi.get).mockRejectedValue(denied(404))
    setup(`/accounts/${account.id}`)
    expect(await screen.findByRole('alert')).toHaveTextContent('Account unavailable')
    expect(transactionsApi.list).not.toHaveBeenCalled()
  })
  it('handles transaction ownership errors without exposing ledger details', async () => {
    vi.mocked(transactionsApi.list).mockRejectedValue(denied(404))
    setup(`/accounts/${account.id}`)
    const section = await screen.findByRole('region', { name: 'Account transactions' })
    expect(await within(section).findByRole('alert')).toHaveTextContent('History unavailable')
    expect(within(section).queryByText(transaction.id)).not.toBeInTheDocument()
    expect(within(section).queryByText(/SECRET|PRIVATE/)).not.toBeInTheDocument()
    expect(transactionsApi.list).toHaveBeenCalledTimes(1)
  })
  it('renders payment history on mobile with usable pagination controls', async () => {
    setViewport(375)
    setup()
    expect(await screen.findByText(payment.id)).toBeVisible()
    expect(screen.getByRole('button', { name: 'Open navigation' })).toBeVisible()
    expect(screen.getByRole('combobox', { name: 'Rows per page' })).toBeVisible()
  })
  it('shows no completed transactions without claiming no payment requests exist', async () => {
    vi.mocked(transactionsApi.list).mockResolvedValue(historyPage([]))
    setup(`/accounts/${account.id}`)
    expect(await screen.findByText('No completed transactions on this page')).toBeVisible()
    expect(screen.getByText(/Pending or rejected payment requests may still appear/)).toBeVisible()
  })
  it('isolates cached history on a customer change', async () => {
    vi.mocked(paymentsApi.list)
      .mockResolvedValueOnce(historyPage([payment]))
      .mockReturnValue(new Promise(() => {}))
    const view = setup()
    await screen.findByText(payment.id)
    view.session(payload.destinationAccountId)
    expect(await screen.findByText('Loading payments…')).toBeVisible()
    expect(screen.queryByText(payment.id)).not.toBeInTheDocument()
    expect(
      view.cache.getQueryState(historyKeys.paymentPage(payload.destinationAccountId, 0, 20)),
    ).toBeDefined()
  })
  it('keeps recovery warnings while navigating uncertain transfer history and details', async () => {
    vi.mocked(paymentsApi.transfer).mockRejectedValue(
      new AxiosError('network', '', undefined, undefined, {
        status: 503,
        data: '',
        statusText: '',
        headers: { location: `/api/payments/${payment.id}` },
        config: {} as never,
      }),
    )
    setup('/transfers')
    const browser = userEvent.setup()
    await browser.click(await screen.findByRole('combobox', { name: /Source account/ }))
    await browser.click(screen.getByRole('option', { name: new RegExp(account.accountNumber) }))
    await browser.type(screen.getByLabelText(/^Recipient account ID/), payload.destinationAccountId)
    await browser.type(screen.getByLabelText(/^Amount/), payload.amount)
    await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm transfer' }))
    await screen.findByText(/Money may already have moved/)
    await browser.click(screen.getByRole('link', { name: 'View payment history' }))
    expect(await screen.findByText(/Viewing history does not clear/)).toBeVisible()
    await browser.click(
      await screen.findByRole('link', { name: `View payment details ${payment.id}` }),
    )
    await screen.findByRole('heading', { name: 'Payment details' })
    await screen.findByText(payment.id)
    expect(sessionStorage.getItem('securepay.transfer.unresolved')).toBe('1')
    await browser.click(screen.getByRole('link', { name: 'Return to transfer recovery' }))
    expect(await screen.findByText(/Money may already have moved/)).toBeVisible()
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
    expect(sessionStorage.getItem('securepay.transfer.unresolved')).toBe('1')
  })
})

it('shows a server-derived review state and refreshes financial reads after completion', async () => {
  vi.mocked(paymentsApi.get).mockResolvedValue({
    ...payment,
    status: 'PENDING',
    completedAt: null,
    lifecycleStatus: 'UNDER_REVIEW',
  })
  const view = setup(`/payments/${payment.id}`)
  const invalidate = vi.spyOn(view.cache, 'invalidateQueries')
  expect(await screen.findByLabelText('Status: Under review')).toBeVisible()
  expect(screen.getByRole('status', { name: 'Payment progress' })).toHaveTextContent(
    'Under review. No completed financial transaction is confirmed.',
  )
  vi.mocked(paymentsApi.get).mockResolvedValue({ ...payment, lifecycleStatus: 'COMPLETED' })
  await userEvent.setup().click(screen.getByRole('button', { name: 'Refresh payment' }))
  expect(await screen.findByLabelText('Status: Completed')).toBeVisible()
  await waitFor(() =>
    expect(invalidate).toHaveBeenCalledWith({ queryKey: accountKeys.all(owner.id) }),
  )
  expect(invalidate).toHaveBeenCalledWith({ queryKey: historyKeys.transactions(owner.id) })
  expect(paymentsApi.transfer).not.toHaveBeenCalled()
})
it('distinguishes processing and review without inventing fraud details', async () => {
  vi.mocked(paymentsApi.list).mockResolvedValue(
    historyPage([
      { ...payment, status: 'PENDING', completedAt: null, lifecycleStatus: 'UNDER_REVIEW' },
      {
        ...payment,
        id: account.id,
        status: 'PENDING',
        completedAt: null,
        lifecycleStatus: 'PROCESSING',
      },
    ]),
  )
  setup()
  expect(await screen.findByLabelText('Status: Under review')).toBeVisible()
  expect(screen.getByLabelText('Status: Processing')).toBeVisible()
  expect(
    screen.queryByText(/fraud probability|threshold|model version|administrator justification/i),
  ).not.toBeInTheDocument()
})
