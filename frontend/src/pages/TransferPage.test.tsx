import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ThemeProvider } from '@mui/material/styles'
import { AxiosError } from 'axios'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { TransferProvider } from '@/context/TransferProvider'
import { AuthContext } from '@/context/auth-context'
import { TransferPage } from '@/pages/TransferPage'
import { paymentsApi } from '@/api/payments'
import { accountsApi } from '@/api/accounts'
import { payment, payload } from '@/test/payments'
import { account } from '@/test/accounts'
import { theme } from '@/theme/theme'
vi.mock('@/api/accounts', () => ({ accountsApi: { list: vi.fn() } }))
vi.mock('@/api/payments', async (original) => ({
  ...(await original<typeof import('@/api/payments')>()),
  paymentsApi: { transfer: vi.fn(), get: vi.fn() },
}))
const owner = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'Ada',
  lastName: 'Test',
  email: 'ada@example.test',
  role: 'CUSTOMER' as const,
  status: 'ACTIVE' as const,
  createdAt: '2026-01-01T00:00:00Z',
}
function setup() {
  const cache = new QueryClient()
  return render(
    <ThemeProvider theme={theme}>
      <QueryClientProvider client={cache}>
        <AuthContext.Provider
          value={{ user: owner, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
        >
          <TransferProvider>
            <MemoryRouter>
              <TransferPage />
            </MemoryRouter>
          </TransferProvider>
        </AuthContext.Provider>
      </QueryClientProvider>
    </ThemeProvider>,
  )
}
async function details(amount = '12.34', destination = payload.destinationAccountId) {
  const browser = userEvent.setup()
  await browser.click(await screen.findByRole('combobox', { name: /Source account/ }))
  await browser.click(screen.getByRole('option', { name: new RegExp(account.accountNumber) }))
  await browser.type(screen.getByLabelText(/^Recipient account ID/), destination)
  await browser.type(screen.getByLabelText(/^Amount/), amount)
  return browser
}
beforeEach(() => {
  sessionStorage.clear()
  vi.resetAllMocks()
  vi.mocked(accountsApi.list).mockResolvedValue([account])
  vi.mocked(paymentsApi.transfer).mockResolvedValue({ payment, replayed: false })
  vi.mocked(paymentsApi.get).mockResolvedValue(payment)
})
afterEach(() => sessionStorage.clear())
describe('three-step transfer workflow', () => {
  it('reviews without posting, permits editing, then confirms exactly one transfer', async () => {
    setup()
    const browser = await details()
    await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
    expect(await screen.findByRole('heading', { name: 'Review transfer' })).toHaveFocus()
    expect(paymentsApi.transfer).not.toHaveBeenCalled()
    expect(screen.getByText('Amount: €12.34')).toBeVisible()
    await browser.click(screen.getByRole('button', { name: 'Edit details' }))
    expect(screen.getByLabelText(/^Amount/)).toHaveValue('12.34')
    expect(screen.getByRole('combobox')).toHaveTextContent(account.accountNumber)
    await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
    await browser.dblClick(screen.getByRole('button', { name: 'Confirm transfer' }))
    expect(await screen.findByText('Transfer completed.')).toBeVisible()
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
    expect(vi.mocked(paymentsApi.transfer).mock.calls[0]?.[0]).toEqual(payload)
  })
  it.each([
    ['0.001', payload.destinationAccountId, /positive EUR amount/],
    ['1000.00', payload.destinationAccountId, /exceeds the current source balance/],
    ['12.34', account.id, /different destination/],
    ['12.34', account.accountNumber, /valid recipient account ID/],
  ])('blocks invalid details %s / %s', async (amount, recipient, message) => {
    setup()
    const browser = await details(amount, recipient)
    await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
    expect(await screen.findByText(message)).toBeVisible()
    expect(paymentsApi.transfer).not.toHaveBeenCalled()
  })
  it('sends exact cents at the database maximum without rounding', async () => {
    vi.mocked(accountsApi.list).mockResolvedValue([{ ...account, balance: 9999999999999999999n }])
    vi.mocked(paymentsApi.transfer).mockResolvedValue({
      payment: { ...payment, amount: 9999999999999999999n },
      replayed: false,
    })
    setup()
    const browser = await details('99999999999999999.99')
    await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
    expect(await screen.findByText('Amount: €99,999,999,999,999,999.99')).toBeVisible()
    await browser.click(screen.getByRole('button', { name: 'Confirm transfer' }))
    expect(await screen.findByText('Transfer completed.')).toBeVisible()
    expect(vi.mocked(paymentsApi.transfer).mock.calls[0]?.[0].amount).toBe('99999999999999999.99')
  })
  it('handles a durable insufficient-funds rejection', async () => {
    vi.mocked(paymentsApi.transfer).mockResolvedValue({
      payment: {
        ...payment,
        status: 'REJECTED',
        failureCode: 'INSUFFICIENT_FUNDS',
        completedAt: null,
      },
      replayed: false,
    })
    setup()
    const browser = await details()
    await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm transfer' }))
    expect(
      await screen.findByText(/Transfer rejected. The source account has insufficient funds/),
    ).toBeVisible()
    expect(
      screen.queryByRole('button', { name: 'Retry original transfer' }),
    ).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Start a new transfer' })).toBeVisible()
  })
  it('keeps an uncertain intent and exposes only explicit original-request retry', async () => {
    vi.mocked(paymentsApi.transfer)
      .mockRejectedValueOnce(new AxiosError('PRIVATE SERVER DETAIL'))
      .mockResolvedValue({ payment, replayed: true })
    setup()
    const browser = await details()
    await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm transfer' }))
    expect(await screen.findByText(/Money may already have moved/)).toBeVisible()
    expect(screen.queryByText(/PRIVATE SERVER DETAIL/)).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Start a new transfer' })).not.toBeInTheDocument()
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
    await browser.click(screen.getByRole('button', { name: 'Retry original transfer' }))
    expect(await screen.findByText(/original payment was returned/)).toBeVisible()
    expect(vi.mocked(paymentsApi.transfer).mock.calls[0]).toEqual(
      vi.mocked(paymentsApi.transfer).mock.calls[1],
    )
  })
  it('checks a pending payment without posting again', async () => {
    vi.mocked(paymentsApi.transfer).mockResolvedValue({
      payment: { ...payment, status: 'PENDING', completedAt: null },
      replayed: false,
    })
    setup()
    const browser = await details()
    await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm transfer' }))
    expect(await screen.findByText(/payment is pending/)).toBeVisible()
    await browser.click(screen.getByRole('button', { name: 'Check payment status' }))
    expect(await screen.findByText('Transfer completed.')).toBeVisible()
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
  })
  it('shows a truthful no-active-accounts state', async () => {
    vi.mocked(accountsApi.list).mockResolvedValue([{ ...account, status: 'FROZEN' }])
    setup()
    expect(await screen.findByRole('heading', { name: 'No active source accounts' })).toBeVisible()
    expect(screen.queryByRole('button', { name: 'Review transfer' })).not.toBeInTheDocument()
  })
  it('blocks new transfers after recovery details are lost', async () => {
    sessionStorage.setItem('securepay.transfer.unresolved', '1')
    setup()
    expect(await screen.findByText(/earlier transfer is unresolved/)).toBeVisible()
    expect(screen.queryByRole('button', { name: 'Review transfer' })).not.toBeInTheDocument()
    expect(paymentsApi.transfer).not.toHaveBeenCalled()
  })
  it('disables result actions while status lookup is pending', async () => {
    vi.mocked(paymentsApi.transfer).mockResolvedValue({
      payment: { ...payment, status: 'PENDING', completedAt: null },
      replayed: false,
    })
    vi.mocked(paymentsApi.get).mockReturnValue(new Promise(() => {}))
    const view = setup()
    const browser = await details()
    await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm transfer' }))
    await browser.click(await screen.findByRole('button', { name: 'Check payment status' }))
    await waitFor(() =>
      expect(screen.getByRole('button', { name: 'Retry original transfer' })).toBeDisabled(),
    )
    view.unmount()
  })
})

it('shows a known under-review transfer and checks status without another POST', async () => {
  vi.mocked(paymentsApi.transfer).mockResolvedValue({
    payment: { ...payment, status: 'PENDING', completedAt: null, lifecycleStatus: 'UNDER_REVIEW' },
    replayed: false,
  })
  setup()
  const browser = await details()
  await browser.click(screen.getByRole('button', { name: 'Review transfer' }))
  await browser.click(screen.getByRole('button', { name: 'Confirm transfer' }))
  expect(await screen.findByLabelText('Status: Under review')).toBeVisible()
  expect(screen.getByRole('status', { name: 'Payment progress' })).toHaveTextContent('Under review')
  await browser.click(screen.getByRole('button', { name: 'Check payment status' }))
  expect(await screen.findByText('Transfer completed.')).toBeVisible()
  expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
  expect(paymentsApi.get).toHaveBeenCalledTimes(1)
})
