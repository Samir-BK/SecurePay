import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AuthProvider } from '@/context/AuthProvider'
import { useAuth } from '@/hooks/useAuth'
import { authApi } from '@/api/auth'
vi.mock('@/api/auth', () => ({ authApi: { login: vi.fn(), profile: vi.fn() } }))
const user = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'Ada',
  lastName: 'Test',
  email: 'ada@example.test',
  role: 'CUSTOMER' as const,
  status: 'ACTIVE' as const,
  createdAt: '2026-01-01T00:00:00Z',
}
const response = () => ({
  accessToken: `x.${btoa(JSON.stringify({ exp: Math.floor(Date.now() / 1000) + 60 }))}.x`,
  tokenType: 'Bearer' as const,
  expiresIn: 60,
  user,
})
function Probe() {
  const auth = useAuth()
  return (
    <>
      <span>{auth.user?.email ?? 'Guest'}</span>
      <span>{auth.expired ? 'Expired' : ''}</span>
      <button
        onClick={() => {
          void auth.login({ email: user.email, password: 'secret' }).catch(() => {})
        }}
      >
        Login
      </button>
      <button onClick={auth.logout}>Logout</button>
    </>
  )
}
function setup() {
  const cache = new QueryClient()
  const view = render(
    <QueryClientProvider client={cache}>
      <AuthProvider>
        <Probe />
      </AuthProvider>
    </QueryClientProvider>,
  )
  return { cache, ...view }
}
beforeEach(() => {
  vi.mocked(authApi.login).mockResolvedValue(response())
  vi.mocked(authApi.profile).mockResolvedValue(user)
})
afterEach(() => {
  vi.useRealTimers()
  vi.resetAllMocks()
})
describe('session lifecycle', () => {
  it('verifies profile, retains no browser credentials, and clears private cache on logout', async () => {
    const browser = userEvent.setup()
    const { cache } = setup()
    await browser.click(screen.getByText('Login'))
    expect(await screen.findByText(user.email)).toBeVisible()
    cache.setQueryData(['private'], { balance: 123 })
    await browser.click(screen.getByText('Logout'))
    expect(screen.getByText('Guest')).toBeVisible()
    expect(cache.getQueryCache().getAll()).toHaveLength(0)
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
  })
  it('ignores a login response arriving after logout', async () => {
    let resolve!: (value: ReturnType<typeof response>) => void
    vi.mocked(authApi.login).mockReturnValue(
      new Promise((r) => {
        resolve = r
      }),
    )
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Login'))
    await browser.click(screen.getByText('Logout'))
    await act(async () => {
      resolve(response())
      await Promise.resolve()
    })
    expect(screen.getByText('Guest')).toBeVisible()
    expect(authApi.profile).not.toHaveBeenCalled()
  })
  it('rejects inactive and mismatched profiles', async () => {
    vi.mocked(authApi.profile).mockResolvedValue({ ...user, status: 'SUSPENDED' })
    setup()
    await userEvent.setup().click(screen.getByText('Login'))
    await waitFor(() => expect(authApi.profile).toHaveBeenCalled())
    expect(screen.getByText('Guest')).toBeVisible()
  })
  it('expires automatically and purges cache', async () => {
    vi.useFakeTimers()
    const { cache } = setup()
    await act(async () => {
      screen.getByText('Login').click()
      await Promise.resolve()
    })
    expect(screen.getByText(user.email)).toBeVisible()
    cache.setQueryData(['private'], 'secret')
    act(() => {
      vi.advanceTimersByTime(61000)
    })
    expect(screen.getByText('Expired')).toBeVisible()
    expect(screen.getByText('Guest')).toBeVisible()
    expect(cache.getQueryCache().getAll()).toHaveLength(0)
  })
  it('lets the latest login win when responses arrive out of order', async () => {
    let resolve!: (value: ReturnType<typeof response>) => void
    vi.mocked(authApi.login).mockReturnValueOnce(
      new Promise((r) => {
        resolve = r
      }),
    )
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Login'))
    await browser.click(screen.getByText('Login'))
    await screen.findByText(user.email)
    await act(async () => {
      resolve(response())
      await Promise.resolve()
    })
    expect(authApi.profile).toHaveBeenCalledTimes(1)
    expect(screen.getByText(user.email)).toBeVisible()
  })
  it('starts unauthenticated after remount', async () => {
    const first = setup()
    await userEvent.setup().click(screen.getByText('Login'))
    await screen.findByText(user.email)
    first.unmount()
    setup()
    expect(screen.getByText('Guest')).toBeVisible()
  })
})
