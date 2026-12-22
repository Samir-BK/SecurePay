import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { AxiosError } from 'axios'
import App from '@/App'
import { AppProviders } from '@/context/AppProviders'
import { adminApi } from '@/api/admin'
import { fundingPayment } from '@/test/funding'
import { paymentsApi } from '@/api/payments'
import { payment } from '@/test/payments'
import { historyPage } from '@/test/history'
import { authApi } from '@/api/auth'
import { accountsApi } from '@/api/accounts'
import { account } from '@/test/accounts'
import { setViewport } from '@/test/viewport'
vi.mock('@/api/admin', async (original) => ({
  ...(await original<typeof import('@/api/admin')>()),
  adminApi: {
    status: vi.fn().mockResolvedValue({ status: 'UP', message: 'Administrator access granted' }),
    fund: vi.fn(),
    get: vi.fn(),
  },
}))
vi.mock('@/api/payments', async (original) => ({
  ...(await original<typeof import('@/api/payments')>()),
  paymentsApi: { get: vi.fn(), list: vi.fn() },
}))
vi.mock('@/api/transactions', () => ({
  transactionsApi: {
    list: vi
      .fn()
      .mockResolvedValue({ content: [], page: 0, size: 20, totalElements: 0n, totalPages: 0 }),
  },
}))
vi.mock('@/api/auth', () => ({
  authApi: {
    refresh: vi.fn(),
    logout: vi.fn(),
    login: vi.fn(),
    profile: vi.fn(),
    register: vi.fn(),
  },
}))
vi.mock('@/api/accounts', () => ({
  accountsApi: { list: vi.fn().mockResolvedValue([]), get: vi.fn(), create: vi.fn() },
}))
const profile = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'Ada',
  lastName: 'Test',
  email: 'ada@example.test',
  role: 'CUSTOMER' as const,
  status: 'ACTIVE' as const,
  createdAt: '2026-01-01T00:00:00Z',
}
function setup(path = '/auth/login', from?: string) {
  return render(
    <MemoryRouter initialEntries={[{ pathname: path, state: from ? { from } : null }]}>
      <AppProviders>
        <App />
      </AppProviders>
    </MemoryRouter>,
  )
}
async function credentials() {
  const browser = userEvent.setup()
  await browser.type(await screen.findByLabelText(/^Email/), profile.email)
  await browser.type(screen.getByLabelText(/^Password/), 'a strong password')
  return browser
}
beforeEach(() => {
  sessionStorage.clear()
  vi.mocked(authApi.refresh).mockRejectedValue({ response: { status: 401 } })
  vi.mocked(authApi.logout).mockResolvedValue(undefined)
  vi.resetAllMocks()
  vi.mocked(authApi.refresh).mockRejectedValue({ response: { status: 401 } })
  vi.mocked(authApi.logout).mockResolvedValue(undefined)
  vi.mocked(adminApi.status).mockResolvedValue({
    status: 'UP',
    message: 'Administrator access granted',
  })
  vi.mocked(adminApi.get).mockResolvedValue(fundingPayment)
  vi.mocked(paymentsApi.get).mockResolvedValue(payment)
  vi.mocked(paymentsApi.list).mockResolvedValue(historyPage([]))
  vi.mocked(accountsApi.list).mockResolvedValue([])
  vi.mocked(accountsApi.get).mockResolvedValue(account)
  setViewport(1280)
  vi.mocked(authApi.login).mockResolvedValue({
    accessToken: `x.${btoa(JSON.stringify({ sid: '550e8400-e29b-41d4-a716-446655440001', exp: Math.floor(Date.now() / 1000) + 60 }))}.x`,
    tokenType: 'Bearer',
    expiresIn: 60,
    user: profile,
  })
  vi.mocked(authApi.profile).mockResolvedValue(profile)
  vi.mocked(authApi.register).mockResolvedValue(profile)
})
describe('forms and protected routes', () => {
  it.each(['/accounts', '/payments', '/admin/funding'])(
    'redirects guest %s to login',
    async (path) => {
      setup(path)
      expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeVisible()
      expect(authApi.profile).not.toHaveBeenCalled()
    },
  )
  it('validates required fields before requests', async () => {
    setup('/auth/register')
    const browser = userEvent.setup()
    await browser.click(await screen.findByRole('button', { name: 'Create account' }))
    expect(await screen.findByText('First name is required')).toBeVisible()
    expect(authApi.register).not.toHaveBeenCalled()
    expect(screen.getByLabelText(/^First name/)).toHaveFocus()
  })
  it('registers customer DTO without signing in', async () => {
    setup('/auth/register')
    const browser = await credentials()
    await browser.type(screen.getByLabelText(/^First name/), 'Ada')
    await browser.type(screen.getByLabelText(/^Last name/), 'Test')
    await browser.click(screen.getByRole('button', { name: 'Create account' }))
    expect(await screen.findByText('Registration complete. Sign in to continue.')).toBeVisible()
    expect(authApi.register).toHaveBeenCalledWith({
      firstName: 'Ada',
      lastName: 'Test',
      email: profile.email,
      password: 'a strong password',
    })
    expect(authApi.login).not.toHaveBeenCalled()
    expect(screen.getByLabelText(/^Password/)).toHaveValue('')
  })
  it('returns to intended customer page and logs out through the user menu', async () => {
    setup('/accounts')
    const browser = await credentials()
    await browser.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('heading', { name: 'Accounts' })).toBeVisible()
    await browser.click(screen.getByRole('button', { name: 'My profile' }))
    expect(await screen.findByText(profile.email)).toBeVisible()
    await browser.click(screen.getByRole('menuitem', { name: 'Sign out' }))
    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeVisible()
  })
  it('returns to an owned account details path after login', async () => {
    setup(`/accounts/${account.id}`)
    const browser = await credentials()
    await browser.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('heading', { name: 'Account details' })).toBeVisible()
    expect(await screen.findByText(account.accountNumber)).toBeVisible()
    expect(accountsApi.get).toHaveBeenCalledWith(account.id, expect.any(AbortSignal))
  })
  it('returns to owned payment details after login', async () => {
    setup(`/payments/${payment.id}`)
    const browser = await credentials()
    await browser.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('heading', { name: 'Payment details' })).toBeVisible()
    expect(await screen.findByText(payment.id)).toBeVisible()
    expect(paymentsApi.get).toHaveBeenCalledWith(payment.id, expect.any(AbortSignal))
  })
  it('blocks customer access to admin workspace after login', async () => {
    setup('/admin/funding')
    const browser = await credentials()
    await browser.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeVisible()
    expect(
      screen.queryByRole('navigation', { name: 'Admin primary navigation' }),
    ).not.toBeInTheDocument()
  })
  it('returns an administrator to a validated administrator payment detail after login', async () => {
    const result = await authApi.login({ email: '', password: '' })
    vi.mocked(authApi.login).mockResolvedValue({ ...result, user: { ...profile, role: 'ADMIN' } })
    vi.mocked(authApi.profile).mockResolvedValue({ ...profile, role: 'ADMIN' })
    setup(`/admin/payments/${payment.id}`)
    const browser = await credentials()
    await browser.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(
      await screen.findByRole('heading', { name: 'Administrator payment details' }),
    ).toBeVisible()
    expect(await screen.findByText(payment.id)).toBeVisible()
    expect(adminApi.get).toHaveBeenCalledWith(payment.id, expect.any(AbortSignal))
  })
  it('routes administrators away from customer workspace', async () => {
    vi.mocked(authApi.profile).mockResolvedValue({ ...profile, role: 'ADMIN' })
    const login = await authApi.login({ email: '', password: '' })
    vi.mocked(authApi.login).mockResolvedValue({ ...login, user: { ...profile, role: 'ADMIN' } })
    setup('/accounts')
    const browser = await credentials()
    await browser.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('heading', { name: 'Admin dashboard' })).toBeVisible()
  })
  it.each([
    'https://outside.test',
    '//outside.test',
    '/admin/funding',
    '/accounts/not-an-id',
    '/payments/not-an-id',
  ])('ignores unsafe login return destination %s', async (from) => {
    setup('/auth/login', from)
    const browser = await credentials()
    await browser.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeVisible()
  })
  it('disables submission while authentication is pending', async () => {
    vi.mocked(authApi.login).mockReturnValue(new Promise(() => {}))
    const view = setup()
    const browser = await credentials()
    await browser.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('button', { name: 'Please wait…' })).toBeDisabled()
    expect(screen.getByLabelText(/^Password/)).toBeDisabled()
    view.unmount()
  })
  it('shows safe field errors from backend validation', async () => {
    vi.mocked(authApi.register).mockRejectedValue(
      new AxiosError('internal', '', undefined, undefined, {
        status: 400,
        data: { validationErrors: { email: 'SECRET', password: 'SECRET', role: 'SECRET' } },
        statusText: '',
        headers: {},
        config: {} as never,
      }),
    )
    setup('/auth/register')
    const browser = await credentials()
    await browser.type(screen.getByLabelText(/^First name/), 'Ada')
    await browser.type(screen.getByLabelText(/^Last name/), 'Test')
    await browser.click(screen.getByRole('button', { name: 'Create account' }))
    expect(await screen.findAllByText('Please check this field.')).toHaveLength(2)
    expect(screen.queryByText('SECRET')).not.toBeInTheDocument()
  })
  it('does not open a workspace when profile verification fails', async () => {
    vi.mocked(authApi.profile).mockRejectedValue(new Error('private diagnostic'))
    setup()
    const browser = await credentials()
    await browser.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Unable to complete your request.')
    expect(screen.queryByRole('heading', { name: 'Dashboard' })).not.toBeInTheDocument()
  })
  it.each([401, 409, 500, 0])(
    'handles failure %s without displaying raw error data',
    async (status) => {
      vi.mocked(authApi.login).mockRejectedValue(
        new AxiosError(
          'sensitive server diagnostic',
          '',
          undefined,
          undefined,
          status
            ? {
                status,
                data: { message: 'SECRET' },
                statusText: '',
                headers: {},
                config: {} as never,
              }
            : undefined,
        ),
      )
      setup()
      const browser = await credentials()
      await browser.click(screen.getByRole('button', { name: 'Sign in' }))
      await waitFor(() => expect(screen.getByRole('alert')).toBeVisible())
      expect(screen.queryByText(/SECRET|sensitive server/)).not.toBeInTheDocument()
      expect(screen.getByLabelText(/^Password/)).toHaveValue('')
    },
  )
})
