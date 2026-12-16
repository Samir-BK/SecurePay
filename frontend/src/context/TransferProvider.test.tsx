import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { AxiosError } from 'axios'
import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import { AuthContext } from '@/context/auth-context'
import { TransferProvider } from '@/context/TransferProvider'
import { useTransfer } from '@/hooks/useTransfer'
import { paymentsApi } from '@/api/payments'
import { historyKeys } from '@/config/history-keys'
import { accountKeys } from '@/hooks/useAccounts'
import { payment, payload } from '@/test/payments'
import type { User } from '@/schemas/auth'
vi.mock('@/api/payments', async (original) => ({
  ...(await original<typeof import('@/api/payments')>()),
  paymentsApi: { transfer: vi.fn(), get: vi.fn() },
}))
const owner: User = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'Ada',
  lastName: 'Test',
  email: 'ada@example.test',
  role: 'CUSTOMER',
  status: 'ACTIVE',
  createdAt: '2026-01-01T00:00:00Z',
}
function Probe() {
  const state = useTransfer()
  return (
    <>
      <span>{state.intent?.phase ?? 'empty'}</span>
      <span>{state.blockedByRecovery ? 'Recovery blocked' : ''}</span>
      <button
        onClick={() => {
          void state.confirm(payload)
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
function setup() {
  const cache = new QueryClient()
  let user: User | null = owner
  const tree = () => (
    <QueryClientProvider client={cache}>
      <AuthContext.Provider
        value={{ user, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
      >
        <TransferProvider>
          <Probe />
        </TransferProvider>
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
  vi.mocked(paymentsApi.transfer).mockResolvedValue({ payment, replayed: false })
  vi.mocked(paymentsApi.get).mockResolvedValue(payment)
})
afterEach(() => sessionStorage.clear())
describe('recoverable transfer intent', () => {
  it('generates one cryptographic key for concurrent confirmations and invalidates accounts', async () => {
    let resolve!: (value: { payment: typeof payment; replayed: boolean }) => void
    vi.mocked(paymentsApi.transfer).mockReturnValue(
      new Promise((r) => {
        resolve = r
      }),
    )
    const { cache } = setup()
    cache.setQueryData(accountKeys.list(owner.id), [])
    const invalidate = vi.spyOn(cache, 'invalidateQueries')
    const browser = userEvent.setup()
    await browser.dblClick(screen.getByText('Confirm'))
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
    const key = vi.mocked(paymentsApi.transfer).mock.calls[0]?.[1]
    expect(key).toMatch(/^[a-f0-9-]{36}$/)
    expect(sessionStorage.getItem('securepay.transfer.unresolved')).toBe('1')
    await act(async () => {
      resolve({ payment, replayed: false })
      await Promise.resolve()
    })
    await screen.findByText('completed')
    expect(sessionStorage.getItem('securepay.transfer.unresolved')).toBeNull()
    expect(invalidate).toHaveBeenCalledWith({ queryKey: accountKeys.all(owner.id) })
  })
  it.each(['COMPLETED', 'PENDING', 'REJECTED', 'UNCERTAIN'] as const)(
    'invalidates owner payment and transaction histories after %s',
    async (status) => {
      if (status === 'UNCERTAIN')
        vi.mocked(paymentsApi.transfer).mockRejectedValue(new AxiosError('network'))
      else
        vi.mocked(paymentsApi.transfer).mockResolvedValue({
          payment: {
            ...payment,
            status,
            failureCode: status === 'REJECTED' ? 'INSUFFICIENT_FUNDS' : null,
            completedAt: status === 'COMPLETED' ? payment.completedAt : null,
          },
          replayed: false,
        })
      const { cache } = setup()
      const invalidate = vi.spyOn(cache, 'invalidateQueries')
      await userEvent.setup().click(screen.getByText('Confirm'))
      await waitFor(() =>
        expect(invalidate).toHaveBeenCalledWith({ queryKey: historyKeys.payments(owner.id) }),
      )
      expect(invalidate).toHaveBeenCalledWith({ queryKey: historyKeys.transactions(owner.id) })
      expect(invalidate).toHaveBeenCalledWith({ queryKey: accountKeys.all(owner.id) })
    },
  )
  it('retains the original key/payload after network uncertainty and never auto retries', async () => {
    vi.mocked(paymentsApi.transfer)
      .mockRejectedValueOnce(new AxiosError('network'))
      .mockResolvedValue({ payment, replayed: true })
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('uncertain')
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
    await browser.dblClick(screen.getByText('Retry'))
    await screen.findByText('completed')
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(2)
    expect(vi.mocked(paymentsApi.transfer).mock.calls[0]).toEqual(
      vi.mocked(paymentsApi.transfer).mock.calls[1],
    )
  })
  it('checks a known pending payment before replaying and avoids replay if already completed', async () => {
    vi.mocked(paymentsApi.transfer).mockResolvedValue({
      payment: { ...payment, status: 'PENDING', completedAt: null },
      replayed: false,
    })
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('pending')
    await browser.click(screen.getByText('Retry'))
    await screen.findByText('completed')
    expect(paymentsApi.get).toHaveBeenCalledWith(payment.id, expect.any(AbortSignal))
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
  })
  it('replays a still pending payment using exactly the original intent', async () => {
    vi.mocked(paymentsApi.transfer)
      .mockResolvedValueOnce({
        payment: { ...payment, status: 'PENDING', completedAt: null },
        replayed: false,
      })
      .mockResolvedValue({ payment, replayed: true })
    vi.mocked(paymentsApi.get).mockResolvedValue({
      ...payment,
      status: 'PENDING',
      completedAt: null,
    })
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('pending')
    await browser.click(screen.getByText('Retry'))
    await screen.findByText('completed')
    expect(vi.mocked(paymentsApi.transfer).mock.calls[0]).toEqual(
      vi.mocked(paymentsApi.transfer).mock.calls[1],
    )
  })
  it('blocks new intents and retries after a key conflict', async () => {
    vi.mocked(paymentsApi.transfer).mockRejectedValue(
      new AxiosError('conflict', '', undefined, undefined, {
        status: 409,
        data: '',
        statusText: '',
        headers: {},
        config: {} as never,
      }),
    )
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('conflict')
    await browser.click(screen.getByText('New'))
    await browser.click(screen.getByText('Retry'))
    await browser.click(screen.getByText('Confirm'))
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
  })
  it('keeps a 503 Location for read-only recovery without posting again', async () => {
    vi.mocked(paymentsApi.transfer).mockRejectedValue(
      new AxiosError('unavailable', '', undefined, undefined, {
        status: 503,
        data: '',
        statusText: '',
        headers: { location: `/api/payments/${payment.id}` },
        config: {} as never,
      }),
    )
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('uncertain')
    expect(paymentsApi.get).not.toHaveBeenCalled()
    await browser.click(screen.getByText('Check'))
    await screen.findByText('completed')
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
  })
  it('retains the first payment ID when a later error supplies a different Location', async () => {
    vi.mocked(paymentsApi.transfer)
      .mockResolvedValueOnce({
        payment: { ...payment, status: 'PENDING', completedAt: null },
        replayed: false,
      })
      .mockRejectedValue(
        new AxiosError('unavailable', '', undefined, undefined, {
          status: 503,
          data: '',
          statusText: '',
          headers: { location: `/api/payments/${payload.destinationAccountId}` },
          config: {} as never,
        }),
      )
    vi.mocked(paymentsApi.get).mockResolvedValue({
      ...payment,
      status: 'PENDING',
      completedAt: null,
    })
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('pending')
    await browser.click(screen.getByText('Retry'))
    await screen.findByText('uncertain')
    await browser.click(screen.getByText('Check'))
    await waitFor(() => expect(paymentsApi.get).toHaveBeenCalledTimes(2))
    expect(vi.mocked(paymentsApi.get).mock.calls.every((call) => call[0] === payment.id)).toBe(true)
  })
  it('does not resubmit when checking a known payment fails', async () => {
    vi.mocked(paymentsApi.transfer).mockResolvedValue({
      payment: { ...payment, status: 'PENDING', completedAt: null },
      replayed: false,
    })
    vi.mocked(paymentsApi.get).mockRejectedValue(new AxiosError('network'))
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('pending')
    await browser.click(screen.getByText('Retry'))
    await screen.findByText('uncertain')
    expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
  })
  it('does not invalidate another session account cache after a late response', async () => {
    let resolve!: (value: { payment: typeof payment; replayed: boolean }) => void
    vi.mocked(paymentsApi.transfer).mockReturnValue(
      new Promise((r) => {
        resolve = r
      }),
    )
    const view = setup()
    const invalidation = vi.spyOn(view.cache, 'invalidateQueries')
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    view.session(null)
    view.cache.clear()
    await act(async () => {
      resolve({ payment, replayed: false })
      await Promise.resolve()
    })
    expect(invalidation).not.toHaveBeenCalled()
    expect(view.cache.getQueryCache().getAll()).toHaveLength(0)
  })
  it.each([400, 403, 404])(
    'preserves the original request after authorization/validation response %s',
    async (status) => {
      vi.mocked(paymentsApi.transfer).mockRejectedValue(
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
      await screen.findByText('blocked')
      await browser.click(screen.getByText('New'))
      await browser.click(screen.getByText('Retry'))
      expect(paymentsApi.transfer).toHaveBeenCalledTimes(1)
    },
  )
  it('retains an unresolved intent across session loss and hides it from other customers', async () => {
    vi.mocked(paymentsApi.transfer)
      .mockRejectedValueOnce(new AxiosError('network'))
      .mockResolvedValue({ payment, replayed: true })
    const view = setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('uncertain')
    view.session(null)
    expect(screen.getByText('empty')).toBeVisible()
    view.session({ ...owner, id: payment.destinationAccountId })
    expect(screen.getByText('Recovery blocked')).toBeVisible()
    view.session({ ...owner })
    expect(screen.getByText('uncertain')).toBeVisible()
    await browser.click(screen.getByText('Retry'))
    await screen.findByText('completed')
    expect(vi.mocked(paymentsApi.transfer).mock.calls[0]).toEqual(
      vi.mocked(paymentsApi.transfer).mock.calls[1],
    )
  })
  it('blocks replacement transfers when reload has lost an unresolved intent', async () => {
    sessionStorage.setItem('securepay.transfer.unresolved', '1')
    setup()
    expect(screen.getByText('Recovery blocked')).toBeVisible()
    await userEvent.setup().click(screen.getByText('Confirm'))
    expect(paymentsApi.transfer).not.toHaveBeenCalled()
  })
  it('permits a fresh key only after a terminal result and explicit new intent', async () => {
    setup()
    const browser = userEvent.setup()
    await browser.click(screen.getByText('Confirm'))
    await screen.findByText('completed')
    await browser.click(screen.getByText('New'))
    await browser.click(screen.getByText('Confirm'))
    await waitFor(() => expect(paymentsApi.transfer).toHaveBeenCalledTimes(2))
    expect(vi.mocked(paymentsApi.transfer).mock.calls[0]?.[1]).not.toBe(
      vi.mocked(paymentsApi.transfer).mock.calls[1]?.[1],
    )
  })
})
