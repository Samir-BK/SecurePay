import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AuthProvider } from '@/context/AuthProvider'
import { useAuth } from '@/hooks/useAuth'
import { authApi } from '@/api/auth'
vi.mock('@/api/auth', () => ({
  authApi: { refresh: vi.fn(), logout: vi.fn(), login: vi.fn(), profile: vi.fn() },
}))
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
  accessToken: `x.${btoa(JSON.stringify({ sid: '550e8400-e29b-41d4-a716-446655440001', exp: Math.floor(Date.now() / 1000) + 60 }))}.x`,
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
  sessionStorage.clear()
  vi.mocked(authApi.refresh).mockRejectedValue({ response: { status: 401 } })
  vi.mocked(authApi.logout).mockResolvedValue(undefined)
  vi.mocked(authApi.login).mockResolvedValue(response())
  vi.mocked(authApi.profile).mockResolvedValue(user)
})
afterEach(() => {
  vi.useRealTimers()
  vi.resetAllMocks()
  vi.mocked(authApi.refresh).mockRejectedValue({ response: { status: 401 } })
  vi.mocked(authApi.logout).mockResolvedValue(undefined)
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
    await act(async () => {
      await vi.advanceTimersByTimeAsync(61000)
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
  it('restores a server session without storing a bearer credential', async () => {
    vi.mocked(authApi.refresh).mockResolvedValue(response())
    setup()
    expect(await screen.findByText(user.email)).toBeVisible()
    expect(authApi.profile).not.toHaveBeenCalled()
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
  })
  it('renews a session once for concurrent focus checks without clearing private data', async () => {
    vi.useFakeTimers()
    vi.mocked(authApi.refresh)
      .mockRejectedValueOnce({ response: { status: 401 } })
      .mockImplementation(async () => {
        await Promise.resolve()
        return response()
      })
    const { cache } = setup()
    await act(async () => {
      await Promise.resolve()
      await Promise.resolve()
    })
    await act(async () => {
      screen.getByText('Login').click()
      await Promise.resolve()
    })
    cache.setQueryData(['private'], 'keep')
    await act(async () => {
      await vi.advanceTimersByTimeAsync(31000)
      window.dispatchEvent(new Event('focus'))
      window.dispatchEvent(new Event('focus'))
      await Promise.resolve()
    })
    expect(screen.getByText(user.email)).toBeVisible()
    expect(cache.getQueryData(['private'])).toBe('keep')
    expect(authApi.refresh).toHaveBeenCalledTimes(2)
  })
  it('blocks automatic restoration after an unconfirmed server logout', async () => {
    vi.mocked(authApi.logout).mockRejectedValue(new Error('Offline'))
    const first = setup()
    await userEvent.setup().click(screen.getByText('Login'))
    await screen.findByText(user.email)
    await userEvent.setup().click(screen.getByText('Logout'))
    await waitFor(() => expect(authApi.logout).toHaveBeenCalled())
    expect(sessionStorage.getItem('securepay.auth.logoutPending')).toBe('1')
    first.unmount()
    vi.mocked(authApi.refresh).mockClear()
    setup()
    await waitFor(() => expect(authApi.logout).toHaveBeenCalledTimes(2))
    expect(authApi.refresh).not.toHaveBeenCalled()
    expect(screen.getByText('Guest')).toBeVisible()
  })
  it('rejects a renewal that changes the authenticated actor', async () => {
    vi.useFakeTimers()
    vi.mocked(authApi.refresh)
      .mockRejectedValueOnce({ response: { status: 401 } })
      .mockResolvedValue({
        ...response(),
        user: { ...user, id: '550e8400-e29b-41d4-a716-446655440099' },
      })
    setup()
    await act(async () => {
      screen.getByText('Login').click()
      await Promise.resolve()
    })
    await act(async () => {
      await vi.advanceTimersByTimeAsync(31000)
    })
    expect(screen.getByText('Guest')).toBeVisible()
    expect(screen.getByText('Expired')).toBeVisible()
  })
})
