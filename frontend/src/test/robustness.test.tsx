import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { Link, MemoryRouter, useLocation } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { getContrastRatio } from '@mui/material/styles'
import { AxiosError } from 'axios'
import { beforeEach, afterEach, expect, it, vi } from 'vitest'
import { RouteAccessibility } from '@/components/RouteAccessibility'
import { RenderErrorBoundary } from '@/components/RenderErrorBoundary'
import { DeferredPaymentProviders } from '@/context/DeferredPaymentProviders'
import { AuthContext } from '@/context/auth-context'
import { useTransfer } from '@/hooks/useTransfer'
import { usePageTitle } from '@/hooks/usePageTitle'
import { paymentsApi } from '@/api/payments'
import { payment, payload } from '@/test/payments'
import { accessibilityColors, theme } from '@/theme/theme'
import { authError, validationFields } from '@/utils/auth-errors'
import type { User } from '@/schemas/auth'
vi.mock('@/api/payments', async (original) => ({
  ...(await original<typeof import('@/api/payments')>()),
  paymentsApi: { transfer: vi.fn(), get: vi.fn() },
}))
const owner: User = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'Test',
  lastName: 'Customer',
  email: 'test@example.test',
  role: 'CUSTOMER',
  status: 'ACTIVE',
  createdAt: payment.createdAt,
}
beforeEach(() => {
  sessionStorage.clear()
  vi.clearAllMocks()
})
afterEach(() => {
  sessionStorage.clear()
  vi.restoreAllMocks()
})
function Page() {
  const { pathname } = useLocation()
  usePageTitle('Same page title')
  return (
    <>
      <h1 id="page-title">Same page title</h1>
      <p>{pathname}</p>
      <Link to="/two">Next route</Link>
    </>
  )
}
it('keeps initial focus and announces/focuses navigation even when page titles match', async () => {
  render(
    <MemoryRouter initialEntries={['/one']}>
      <RouteAccessibility />
      <Page />
    </MemoryRouter>,
  )
  expect(document.body).toHaveFocus()
  await userEvent.setup().click(screen.getByRole('link'))
  await waitFor(() => expect(screen.getByRole('heading')).toHaveFocus())
  expect(document.querySelector('[aria-live="polite"]')).toHaveTextContent('Same page title')
  expect(document.title).toBe('Same page title | SecurePay')
})
function IntentProbe({ crash }: { crash: boolean }) {
  const transfer = useTransfer()
  if (crash) throw new Error('private token: never show this')
  return (
    <>
      <span>{transfer.intent?.phase ?? 'empty'}</span>
      <span>{transfer.blockedByRecovery ? 'Recovery blocked' : ''}</span>
      <button
        onClick={() => {
          void transfer.confirm(payload)
        }}
      >
        Confirm
      </button>
      <button
        onClick={() => {
          void transfer.retry()
        }}
      >
        Retry
      </button>
    </>
  )
}
function FinancialScreen() {
  const [crash, setCrash] = useState(false)
  return (
    <>
      <button onClick={() => setCrash(true)}>Crash screen</button>
      <RenderErrorBoundary onRecover={() => setCrash(false)}>
        <IntentProbe crash={crash} />
      </RenderErrorBoundary>
    </>
  )
}
function financialSetup(initial: User | null = owner) {
  const cache = new QueryClient()
  let user = initial
  const tree = () => (
    <QueryClientProvider client={cache}>
      <AuthContext.Provider
        value={{ user, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
      >
        <DeferredPaymentProviders>
          {user ? <FinancialScreen /> : <p>Signed out</p>}
        </DeferredPaymentProviders>
      </AuthContext.Provider>
    </QueryClientProvider>
  )
  const view = render(tree())
  return {
    ...view,
    session(next: User | null) {
      user = next
      view.rerender(tree())
    },
  }
}
it('retains the original financial intent through a render error without leaking details or auto retrying', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => undefined)
  vi.mocked(paymentsApi.transfer)
    .mockRejectedValueOnce(new AxiosError('network'))
    .mockResolvedValue({ payment, replayed: true })
  financialSetup()
  const browser = userEvent.setup()
  await browser.click(await screen.findByText('Confirm'))
  await screen.findByText('uncertain')
  await browser.click(screen.getByText('Crash screen'))
  expect(screen.getByRole('heading', { name: 'Application unavailable' })).toHaveFocus()
  expect(screen.queryByText(/private token/)).not.toBeInTheDocument()
  expect(sessionStorage.getItem('securepay.transfer.unresolved')).toBe('1')
  await browser.click(screen.getByText('Open recovery screen'))
  await screen.findByText('uncertain')
  expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
  await browser.click(screen.getByText('Retry'))
  await screen.findByText('completed')
  expect(vi.mocked(paymentsApi.transfer).mock.calls[0]).toEqual(
    vi.mocked(paymentsApi.transfer).mock.calls[1],
  )
})
it('keeps lazily loaded recovery providers mounted across logout and isolates different users', async () => {
  vi.mocked(paymentsApi.transfer)
    .mockRejectedValueOnce(new AxiosError('network'))
    .mockResolvedValue({ payment, replayed: true })
  const view = financialSetup(null)
  expect(screen.getByText('Signed out')).toBeVisible()
  view.session(owner)
  const browser = userEvent.setup()
  await browser.click(await screen.findByText('Confirm'))
  await screen.findByText('uncertain')
  view.session(null)
  expect(screen.queryByText('uncertain')).not.toBeInTheDocument()
  view.session({ ...owner, id: payment.destinationAccountId })
  await screen.findByText('Recovery blocked')
  expect(screen.queryByText('uncertain')).not.toBeInTheDocument()
  view.session(owner)
  await screen.findByText('uncertain')
  await browser.click(screen.getByText('Retry'))
  await screen.findByText('completed')
  expect(vi.mocked(paymentsApi.transfer).mock.calls[0]).toEqual(
    vi.mocked(paymentsApi.transfer).mock.calls[1],
  )
})
it('uses AA contrast for core text, action colors, input boundaries and two-tone focus rings', () => {
  for (const background of [theme.palette.background.paper, theme.palette.background.default]) {
    for (const color of [
      theme.palette.text.primary,
      theme.palette.text.secondary,
      theme.palette.primary.main,
      theme.palette.secondary.main,
      theme.palette.success.main,
      theme.palette.warning.main,
      theme.palette.error.main,
      theme.palette.info.main,
    ])
      expect(getContrastRatio(color, background)).toBeGreaterThanOrEqual(4.5)
    expect(getContrastRatio(accessibilityColors.inputBorder, background)).toBeGreaterThanOrEqual(3)
    expect(getContrastRatio(accessibilityColors.focus, background)).toBeGreaterThanOrEqual(3)
  }
  expect(getContrastRatio('#ffffff', theme.palette.primary.dark)).toBeGreaterThanOrEqual(3)
})
it('keeps safe authentication errors with type-only transport detection', () => {
  const error = new AxiosError('private', '', undefined, undefined, {
    status: 400,
    data: { validationErrors: { email: 'private' } },
    statusText: '',
    headers: {},
    config: {} as never,
  })
  expect(authError(error)).toBe('Check your details and try again.')
  expect(validationFields(error)).toEqual(['email'])
  expect(validationFields({ isAxiosError: false })).toEqual([])
  expect(authError(new Error('private'))).not.toContain('private')
})
