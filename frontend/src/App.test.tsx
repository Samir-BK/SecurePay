import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import App from '@/App'
import { AppProviders } from '@/context/AppProviders'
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
  paymentsApi: {
    list: vi
      .fn()
      .mockResolvedValue({ content: [], page: 0, size: 20, totalElements: 0n, totalPages: 0 }),
  },
}))
vi.mock('@/api/transactions', () => ({
  transactionsApi: {
    list: vi
      .fn()
      .mockResolvedValue({ content: [], page: 0, size: 20, totalElements: 0n, totalPages: 0 }),
  },
}))
vi.mock('@/api/accounts', () => ({
  accountsApi: { list: vi.fn().mockResolvedValue([]), get: vi.fn(), create: vi.fn() },
}))
const session = vi.hoisted(() => ({ role: 'CUSTOMER' }))
vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({
    user:
      session.role === 'GUEST'
        ? null
        : { firstName: 'Test', lastName: 'User', email: 'test@example.test', role: session.role },
    busy: false,
    expired: false,
    logout: vi.fn(),
  }),
}))

function renderApp(path = '/dashboard') {
  session.role =
    path.startsWith('/auth') || ['/login', '/register'].includes(path)
      ? 'GUEST'
      : path.startsWith('/admin')
        ? 'ADMIN'
        : 'CUSTOMER'
  return render(
    <MemoryRouter initialEntries={[path]}>
      <AppProviders>
        <App />
      </AppProviders>
    </MemoryRouter>,
  )
}

beforeEach(() => {
  setViewport(1280)
})

describe('nested application routes', () => {
  it.each([
    ['/', 'Dashboard', 'Customer primary navigation'],
    ['/dashboard', 'Dashboard', 'Customer primary navigation'],
    ['/accounts', 'Accounts', 'Customer primary navigation'],
    ['/transfers', 'Transfers', 'Customer primary navigation'],
    ['/payments', 'Payments', 'Customer primary navigation'],
    ['/admin', 'Admin dashboard', 'Admin primary navigation'],
    ['/admin/dashboard', 'Admin dashboard', 'Admin primary navigation'],
    ['/admin/funding', 'Funding', 'Admin primary navigation'],
    ['/auth', 'Sign in', 'Authentication navigation'],
    ['/auth/login', 'Sign in', 'Authentication navigation'],
    ['/auth/register', 'Create account', 'Authentication navigation'],
    ['/login', 'Sign in', 'Authentication navigation'],
    ['/register', 'Create account', 'Authentication navigation'],
  ])('renders %s in its matching layout', async (path, title, navigation) => {
    renderApp(path)
    expect(await screen.findByRole('heading', { level: 1, name: title })).toBeVisible()
    expect(screen.getByRole('main')).toHaveAttribute('aria-labelledby', 'page-title')
    expect(screen.getByRole('banner')).toBeInTheDocument()
    expect(screen.getByRole('navigation', { name: navigation })).toBeVisible()
    await waitFor(() => expect(document.title).toBe(`${title} | SecurePay`))
  })

  it('marks the active customer link and supports keyboard navigation', async () => {
    const user = userEvent.setup()
    renderApp('/accounts')
    await screen.findByRole('heading', { level: 1, name: 'Accounts' })
    const nav = screen.getByRole('navigation', { name: 'Customer primary navigation' })
    expect(within(nav).getByRole('link', { name: 'Accounts' })).toHaveAttribute(
      'aria-current',
      'page',
    )
    expect(within(nav).getByRole('link', { name: 'Dashboard' })).not.toHaveAttribute('aria-current')
    within(nav).getByRole('link', { name: 'Payments' }).focus()
    await user.keyboard('{Enter}')
    expect(await screen.findByRole('heading', { level: 1, name: 'Payments' })).toBeVisible()
    expect(within(nav).getByRole('link', { name: 'Payments' })).toHaveAttribute(
      'aria-current',
      'page',
    )
  })

  it('keeps admin navigation distinct for the authenticated administrator', async () => {
    renderApp('/admin/funding')
    await screen.findByRole('heading', { level: 1, name: 'Funding' })
    expect(screen.getByRole('navigation', { name: 'Admin primary navigation' })).toBeVisible()
    expect(screen.queryByRole('link', { name: 'Accounts' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /fund account/i })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'My profile' })).toBeVisible()
  })

  it('allows keyboard users to skip the navigation', async () => {
    const user = userEvent.setup()
    renderApp()
    await screen.findByRole('heading', { level: 1, name: 'Dashboard' })
    await user.tab()
    expect(screen.getByRole('link', { name: 'Skip to main content' })).toHaveFocus()
    await user.keyboard('{Enter}')
    expect(screen.getByRole('main')).toHaveFocus()
  })

  it('switches authentication forms', async () => {
    const user = userEvent.setup()
    renderApp('/auth/login')
    await screen.findByRole('heading', { level: 1, name: 'Sign in' })
    const nav = screen.getByRole('navigation', { name: 'Authentication navigation' })
    expect(within(nav).getByRole('link', { name: 'Sign in' })).toHaveAttribute(
      'aria-current',
      'page',
    )
    await user.click(within(nav).getByRole('link', { name: 'Create account' }))
    expect(await screen.findByRole('heading', { level: 1, name: 'Create account' })).toBeVisible()
    expect(screen.getByLabelText(/^Password/)).toBeVisible()
  })

  it.each([
    ['/unknown', 'Dashboard'],
    ['/admin/unknown', 'Admin dashboard'],
    ['/auth/unknown', 'Sign in'],
  ])('returns from %s to the matching layout home', async (path, title) => {
    const user = userEvent.setup()
    renderApp(path)
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    await user.click(screen.getByRole('link', { name: 'Return home' }))
    expect(await screen.findByRole('heading', { level: 1, name: title })).toBeVisible()
  })
})

describe('mobile navigation', () => {
  beforeEach(() => {
    setViewport(375)
  })

  it.each([
    ['/accounts', 'Accounts', 'Customer navigation', 'Transfers'],
    ['/admin/dashboard', 'Admin dashboard', 'Admin navigation', 'Funding'],
  ])(
    'opens, closes on Escape, restores focus, and navigates at %s',
    async (path, title, label, next) => {
      const user = userEvent.setup()
      renderApp(path)
      await screen.findByRole('heading', { level: 1, name: title })
      const menu = screen.getByRole('button', { name: 'Open navigation' })
      expect(menu).toHaveAttribute('aria-expanded', 'false')
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
      await user.click(menu)
      expect(menu).toHaveAttribute('aria-expanded', 'true')
      expect(await screen.findByRole('dialog', { name: label })).toBeVisible()
      await user.keyboard('{Escape}')
      await waitFor(() => {
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
      })
      expect(menu).toHaveFocus()
      await user.keyboard('{Enter}')
      const dialog = await screen.findByRole('dialog', { name: label })
      await user.click(within(dialog).getByRole('link', { name: next }))
      expect(await screen.findByRole('heading', { level: 1, name: next })).toBeVisible()
      await waitFor(() => {
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
      })
      expect(menu).toHaveAttribute('aria-expanded', 'false')
    },
  )

  it('contains keyboard focus while the navigation drawer is open', async () => {
    const user = userEvent.setup()
    renderApp()
    await screen.findByRole('heading', { level: 1, name: 'Dashboard' })
    await user.click(screen.getByRole('button', { name: 'Open navigation' }))
    const dialog = await screen.findByRole('dialog', { name: 'Customer navigation' })
    for (let i = 0; i < 10; i++) {
      await user.tab()
      expect(dialog.contains(document.activeElement)).toBe(true)
    }
    await user.click(within(dialog).getByRole('button', { name: 'Close navigation' }))
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    })
  })

  it('renders authentication branding and navigation on a small screen', async () => {
    renderApp('/auth/login')
    await screen.findByRole('heading', { level: 1, name: 'Sign in' })
    expect(screen.getByRole('link', { name: 'SecurePay home' })).toBeVisible()
    expect(
      screen.queryByRole('complementary', { name: 'SecurePay introduction' }),
    ).not.toBeInTheDocument()
    expect(screen.getByRole('navigation', { name: 'Authentication navigation' })).toBeVisible()
  })
})
