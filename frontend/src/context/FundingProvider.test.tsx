import { act, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { AxiosError } from 'axios'
import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import { AuthContext } from '@/context/auth-context'
import { FundingProvider } from '@/context/FundingProvider'
import { useFunding } from '@/hooks/useFunding'
import { adminApi } from '@/api/admin'
import { adminKeys } from '@/config/admin-keys'
import { historyKeys } from '@/config/history-keys'
import { fundingPayment, fundingPayload } from '@/test/funding'
import type { User } from '@/schemas/auth'
vi.mock('@/api/admin', async (original) => ({
  ...(await original<typeof import('@/api/admin')>()),
  adminApi: { fund: vi.fn(), get: vi.fn(), status: vi.fn() },
}))
const owner: User = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'Admin',
  lastName: 'Test',
  email: 'admin@example.test',
  role: 'ADMIN',
  status: 'ACTIVE',
  createdAt: fundingPayment.createdAt,
}
function Probe() {
  const state = useFunding()
  return (
    <>
      <span>{state.intent?.phase ?? 'empty'}</span>
      <span>{state.blockedByRecovery ? 'Recovery blocked' : ''}</span>
      <button
        onClick={() => {
          void state.confirm(fundingPayload)
        }}
      >
        Confirm
      </button>
      <button
        onClick={() => {
          void state.retry()
        }}
      >
        Retry
      </button>
      <button
        onClick={() => {
          void state.check()
        }}
      >
        Check
      </button>
      <button onClick={state.startNew}>New</button>
    </>
  )
}
function setup(initial: User | null = owner) {
  const cache = new QueryClient()
  let user = initial
  const tree = () => (
    <QueryClientProvider client={cache}>
      <AuthContext.Provider
        value={{ user, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
      >
        <FundingProvider>
          <Probe />
        </FundingProvider>
      </AuthContext.Provider>
    </QueryClientProvider>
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
beforeEach(() => {
  sessionStorage.clear()
  vi.resetAllMocks()
  vi.mocked(adminApi.fund).mockResolvedValue({ payment: fundingPayment, replayed: false })
  vi.mocked(adminApi.get).mockResolvedValue(fundingPayment)
})
afterEach(() => sessionStorage.clear())
describe('administrator funding intent isolation', () => {
  it.each([null, { ...owner, role: 'CUSTOMER' as const }])(
    'refuses non-administrator funding',
    async (user) => {
      setup(user)
      await userEvent.setup().click(screen.getByText('Confirm'))
      expect(adminApi.fund).not.toHaveBeenCalled()
    },
  )
  it('generates one cryptographic intent for concurrent confirmations', async () => {
    let resolve!: (value: { payment: typeof fundingPayment; replayed: boolean }) => void
    vi.mocked(adminApi.fund).mockReturnValue(
      new Promise((r) => {
        resolve = r
      }),
    )
    setup()
    const browser = userEvent.setup()
    await browser.dblClick(screen.getByText('Confirm'))
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
    expect(vi.mocked(adminApi.fund).mock.calls[0]?.[1]).toMatch(/^[a-f0-9-]{36}$/)
    expect(sessionStorage.getItem('securepay.funding.unresolved')).toBe('1')
    await act(async () => {
      resolve({ payment: fundingPayment, replayed: false })
      await Promise.resolve()
    })
    await screen.findByText('completed')
    expect(sessionStorage.getItem('securepay.funding.unresolved')).toBeNull()
  })
  it('preserves payload and key after uncertainty without automatic retry', async () => {
    vi.mocked(adminApi.fund)
      .mockRejectedValueOnce(new AxiosError('network'))
      .mockResolvedValue({ payment: fundingPayment, replayed: true })
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('uncertain')
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
    await browser.dblClick(screen.getByText('Retry'))
    await screen.findByText('completed')
    expect(adminApi.fund).toHaveBeenCalledTimes(2)
    expect(vi.mocked(adminApi.fund).mock.calls[0]).toEqual(vi.mocked(adminApi.fund).mock.calls[1])
  })
  it('checks a known pending payment before replay and stops if completed', async () => {
    vi.mocked(adminApi.fund).mockResolvedValue({
      payment: { ...fundingPayment, status: 'PENDING', completedAt: null },
      replayed: false,
    })
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('pending')
    await browser.click(screen.getByText('Retry'))
    await screen.findByText('completed')
    expect(adminApi.get).toHaveBeenCalledWith(fundingPayment.id, expect.any(AbortSignal))
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
  })
  it('uses a 503 administrator Location for read-only recovery', async () => {
    vi.mocked(adminApi.fund).mockRejectedValue(
      new AxiosError('unavailable', '', undefined, undefined, {
        status: 503,
        data: '',
        statusText: '',
        headers: { location: `/api/admin/payments/${fundingPayment.id}` },
        config: {} as never,
      }),
    )
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('uncertain')
    await browser.click(screen.getByText('Check'))
    await screen.findByText('completed')
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
  })
  it.each([400, 403, 404, 409])(
    'keeps blocked/conflicting funding %s from being replaced',
    async (status) => {
      vi.mocked(adminApi.fund).mockRejectedValue(
        new AxiosError('private', '', undefined, undefined, {
          status,
          data: '',
          statusText: '',
          headers: {},
          config: {} as never,
        }),
      )
      setup()
      const browser = userEvent.setup()
      await browser.click(screen.getByText('Confirm'))
      await screen.findByText(status === 409 ? 'conflict' : 'blocked')
      await browser.click(screen.getByText('New'))
      await browser.click(screen.getByText('Retry'))
      await browser.click(screen.getByText('Confirm'))
      expect(adminApi.fund).toHaveBeenCalledTimes(1)
    },
  )
  it('hides funding state from another administrator and customer, then recovers for the original administrator', async () => {
    vi.mocked(adminApi.fund)
      .mockRejectedValueOnce(new AxiosError('network'))
      .mockResolvedValue({ payment: fundingPayment, replayed: true })
    const view = setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('uncertain')
    view.session(null)
    expect(screen.getByText('empty')).toBeVisible()
    view.session({ ...owner, id: fundingPayment.id })
    expect(screen.getByText('empty')).toBeVisible()
    await browser.click(screen.getByText('Retry'))
    view.session({ ...owner, role: 'CUSTOMER' })
    expect(screen.getByText('empty')).toBeVisible()
    await browser.click(screen.getByText('Confirm'))
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
    view.session({ ...owner })
    await browser.click(screen.getByText('Retry'))
    await screen.findByText('completed')
    expect(vi.mocked(adminApi.fund).mock.calls[0]).toEqual(vi.mocked(adminApi.fund).mock.calls[1])
  })
  it('does not resubmit if the administrator changes during a pending status check', async () => {
    vi.mocked(adminApi.fund).mockResolvedValue({
      payment: { ...fundingPayment, status: 'PENDING', completedAt: null },
      replayed: false,
    })
    const view = setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('pending')
    vi.mocked(adminApi.get).mockImplementation(() => {
      view.session({ ...owner, id: fundingPayment.id })
      return Promise.resolve({ ...fundingPayment, status: 'PENDING', completedAt: null })
    })
    await browser.click(screen.getByText('Retry'))
    expect(adminApi.fund).toHaveBeenCalledTimes(1)
    expect(screen.getByText('empty')).toBeVisible()
  })
  it('invalidates only the current administrator payment cache', async () => {
    const { cache } = setup()
    cache.setQueryData(historyKeys.payments(owner.id), ['customer-data'])
    const invalidate = vi.spyOn(cache, 'invalidateQueries')
    await userEvent.setup().click(screen.getByText('Confirm'))
    await screen.findByText('completed')
    expect(invalidate).toHaveBeenCalledExactlyOnceWith({ queryKey: adminKeys.payments(owner.id) })
    expect(cache.getQueryData(historyKeys.payments(owner.id))).toEqual(['customer-data'])
  })
  it('does not invalidate a new session after a late response', async () => {
    let resolve!: (value: { payment: typeof fundingPayment; replayed: boolean }) => void
    vi.mocked(adminApi.fund).mockReturnValue(
      new Promise((r) => {
        resolve = r
      }),
    )
    const view = setup()
    const invalidate = vi.spyOn(view.cache, 'invalidateQueries')
    await userEvent.setup().click(screen.getByText('Confirm'))
    view.session(null)
    view.cache.clear()
    await act(async () => {
      resolve({ payment: fundingPayment, replayed: false })
      await Promise.resolve()
    })
    expect(invalidate).not.toHaveBeenCalled()
    expect(view.cache.getQueryCache().getAll()).toHaveLength(0)
  })
  it('blocks replacement funding after lost recovery details', async () => {
    sessionStorage.setItem('securepay.funding.unresolved', '1')
    setup()
    expect(screen.getByText('Recovery blocked')).toBeVisible()
    await userEvent.setup().click(screen.getByText('Confirm'))
    expect(adminApi.fund).not.toHaveBeenCalled()
  })
  it('keeps transfer and funding reload markers separate', async () => {
    sessionStorage.setItem('securepay.transfer.unresolved', '1')
    setup()
    await userEvent.setup().click(screen.getByText('Confirm'))
    await screen.findByText('completed')
    expect(sessionStorage.getItem('securepay.transfer.unresolved')).toBe('1')
  })
})
