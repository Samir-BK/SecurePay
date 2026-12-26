import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ThemeProvider } from '@mui/material/styles'
import { AxiosError } from 'axios'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import App from '@/App'
import { accountsApi } from '@/api/accounts'
import { AuthContext } from '@/context/auth-context'
import { accountKeys } from '@/hooks/useAccounts'
import { account } from '@/test/accounts'
import type { Account } from '@/schemas/account'
import { setViewport } from '@/test/viewport'
import { theme } from '@/theme/theme'
vi.mock('@/api/transactions', () => ({
  transactionsApi: {
    list: vi
      .fn()
      .mockResolvedValue({ content: [], page: 0, size: 20, totalElements: 0n, totalPages: 0 }),
  },
}))
vi.mock('@/api/accounts', () => ({ accountsApi: { list: vi.fn(), get: vi.fn(), create: vi.fn() } }))
const owner = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'Ada',
  lastName: 'Lovelace',
  email: 'ada@example.test',
  role: 'CUSTOMER' as const,
  status: 'ACTIVE' as const,
  createdAt: '2026-01-01T00:00:00Z',
}
function setup(path = '/accounts') {
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  const view = render(
    <ThemeProvider theme={theme}>
      <QueryClientProvider client={cache}>
        <AuthContext.Provider
          value={{ user: owner, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
        >
          <MemoryRouter initialEntries={[path]}>
            <App />
          </MemoryRouter>
        </AuthContext.Provider>
      </QueryClientProvider>
    </ThemeProvider>,
  )
  return { cache, ...view }
}
function denied(status: number) {
  return new AxiosError('PRIVATE SERVER DIAGNOSTIC', '', undefined, undefined, {
    status,
    statusText: '',
    data: {},
    headers: {},
    config: {} as never,
  })
}
beforeEach(() => {
  vi.resetAllMocks()
  setViewport(1280)
  vi.mocked(accountsApi.list).mockResolvedValue([account])
  vi.mocked(accountsApi.get).mockResolvedValue(account)
  vi.mocked(accountsApi.create).mockResolvedValue({ ...account, balance: 0n })
})
describe('customer accounts lifecycle', () => {
  it('displays real identity, exact total and account count across statuses', async () => {
    vi.mocked(accountsApi.list).mockResolvedValue([
      { ...account, balance: 9999999999999999999n },
      {
        ...account,
        id: '550e8400-e29b-41d4-a716-446655440002',
        accountNumber: '00012345678901234568',
        balance: 1n,
        status: 'FROZEN',
      },
    ])
    setup('/dashboard')
    await screen.findByText('Total balance')
    expect(screen.getByRole('main')).toHaveTextContent('€100,000,000,000,000,000.00')
    expect(screen.getByText('Welcome, Ada Lovelace.')).toBeVisible()
    expect(screen.getByText(owner.email)).toBeVisible()
    expect(screen.getByText('2')).toBeVisible()
    expect(screen.getByLabelText('Status: Frozen')).toBeVisible()
  })
  it('lists account numbers as strings and opens details', async () => {
    setup()
    const browser = userEvent.setup()
    const link = await screen.findByRole('link', { name: `View account ${account.accountNumber}` })
    await browser.click(link)
    expect(await screen.findByRole('heading', { name: 'Account details' })).toBeVisible()
    expect(await screen.findByText(account.accountNumber)).toBeVisible()
    expect(screen.getByText('€123.45')).toBeVisible()
    expect(screen.getByRole('link', { name: 'Accounts', current: 'page' })).toBeVisible()
  })
  it.each(['/accounts', '/dashboard'])('shows truthful empty state at %s', async (path) => {
    vi.mocked(accountsApi.list).mockResolvedValue([])
    setup(path)
    expect(await screen.findByText('No accounts yet')).toBeVisible()
    if (path === '/dashboard') expect(screen.getByText('€0.00')).toBeVisible()
  })
  it('shows loading without a fabricated zero balance', async () => {
    vi.mocked(accountsApi.list).mockReturnValue(new Promise(() => {}))
    setup('/dashboard')
    expect(await screen.findByRole('status')).toHaveTextContent('Loading dashboard')
    expect(screen.queryByText('€0.00')).not.toBeInTheDocument()
  })
  it('creates once, invalidates the list, and caches detail', async () => {
    let resolve!: (value: Account) => void
    vi.mocked(accountsApi.list).mockResolvedValueOnce([]).mockResolvedValue([account])
    vi.mocked(accountsApi.create).mockReturnValue(
      new Promise((r) => {
        resolve = r
      }),
    )
    const { cache } = setup()
    const browser = userEvent.setup()
    await screen.findByText('No accounts yet')
    await browser.click(screen.getByRole('button', { name: 'Create account' }))
    const dialog = await screen.findByRole('dialog')
    expect(within(dialog).getByText(/zero balance/)).toBeVisible()
    await browser.dblClick(within(dialog).getByRole('button', { name: 'Confirm creation' }))
    expect(accountsApi.create).toHaveBeenCalledTimes(1)
    expect(screen.getByRole('button', { name: 'Creating…' })).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeDisabled()
    resolve({ ...account, balance: 0n })
    expect(await screen.findByText('Account created successfully.')).toBeVisible()
    expect(await screen.findByText(account.accountNumber)).toBeVisible()
    expect(cache.getQueryData(accountKeys.detail(owner.id, account.id))).toMatchObject({
      balance: 0n,
    })
    expect(accountsApi.list).toHaveBeenCalledTimes(2)
  })
  it('keeps creation disabled across workspace navigation while a request is pending', async () => {
    let resolve!: (value: Account) => void
    vi.mocked(accountsApi.create).mockReturnValue(
      new Promise((r) => {
        resolve = r
      }),
    )
    setup('/dashboard')
    const browser = userEvent.setup()
    await browser.click(await screen.findByRole('button', { name: 'Create account' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm creation' }))
    // Browser routing can still change while a request is pending, even with a modal open.
    window.history.replaceState(null, '', '/')
    const accountsLink = screen.getByRole('link', { name: 'Accounts', hidden: true })
    await browser.click(accountsLink)
    expect(await screen.findByRole('heading', { name: 'Accounts' })).toBeVisible()
    expect(screen.getByRole('button', { name: 'Create account' })).toBeDisabled()
    resolve(account)
    await waitFor(() =>
      expect(screen.getByRole('button', { name: 'Create account' })).toBeEnabled(),
    )
    expect(accountsApi.create).toHaveBeenCalledTimes(1)
  })
  it('does not post when creation is cancelled and restores focus', async () => {
    setup()
    const browser = userEvent.setup()
    const button = await screen.findByRole('button', { name: 'Create account' })
    await browser.click(button)
    await browser.click(screen.getByRole('button', { name: 'Cancel' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(button).toHaveFocus()
    expect(accountsApi.create).not.toHaveBeenCalled()
  })
  it.each([404, 403])(
    'handles detail access error %s without retry or diagnostics',
    async (status) => {
      vi.mocked(accountsApi.get).mockRejectedValue(denied(status))
      setup(`/accounts/${account.id}`)
      expect(await screen.findByRole('alert')).toHaveTextContent(
        status === 404 ? 'Account unavailable' : 'Access unavailable',
      )
      expect(screen.queryByRole('button', { name: 'Try again' })).not.toBeInTheDocument()
      expect(screen.queryByText(account.accountNumber)).not.toBeInTheDocument()
      expect(screen.queryByText(/PRIVATE SERVER/)).not.toBeInTheDocument()
      expect(accountsApi.get).toHaveBeenCalledTimes(1)
    },
  )
  it('rejects an invalid detail ID without sending a request', async () => {
    setup('/accounts/not-an-id')
    expect(await screen.findByText('Account unavailable')).toBeVisible()
    expect(accountsApi.get).not.toHaveBeenCalled()
  })
  it('offers retry for a failed read without displaying a false zero', async () => {
    vi.mocked(accountsApi.list).mockRejectedValueOnce(new Error('PRIVATE')).mockResolvedValue([])
    setup('/dashboard')
    const browser = userEvent.setup()
    expect(await screen.findByRole('alert')).toBeVisible()
    expect(screen.queryByText('€0.00')).not.toBeInTheDocument()
    await browser.click(screen.getByRole('button', { name: 'Try again' }))
    expect(await screen.findByText('No accounts yet')).toBeVisible()
  })
  it('does not automatically retry an ambiguous create failure', async () => {
    vi.mocked(accountsApi.create).mockRejectedValue(denied(503))
    setup()
    const browser = userEvent.setup()
    await browser.click(await screen.findByRole('button', { name: 'Create account' }))
    await browser.click(screen.getByRole('button', { name: 'Confirm creation' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('the account may already exist')
    expect(accountsApi.create).toHaveBeenCalledTimes(1)
    expect(screen.queryByRole('button', { name: 'Confirm creation' })).not.toBeInTheDocument()
    await browser.click(screen.getByRole('button', { name: 'Refresh accounts' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(accountsApi.create).toHaveBeenCalledTimes(1)
  })
  it('copies the account ID, not the account number', async () => {
    const browser = userEvent.setup()
    setup(`/accounts/${account.id}`)
    await browser.click(await screen.findByRole('button', { name: 'Copy account ID' }))
    expect(await screen.findByText('Account ID copied')).toBeVisible()
    expect(await navigator.clipboard.readText()).toBe(account.id)
  })
  it('supports mobile account details', async () => {
    setViewport(375)
    setup(`/accounts/${account.id}`)
    expect(await screen.findByText(account.accountNumber)).toBeVisible()
    expect(screen.getByRole('button', { name: 'Open navigation' })).toBeVisible()
  })
})
