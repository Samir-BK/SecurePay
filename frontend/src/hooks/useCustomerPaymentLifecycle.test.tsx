import { renderHook, act, cleanup } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import type { PropsWithChildren } from 'react'
import { beforeEach, afterEach, expect, it, vi } from 'vitest'
import { AuthContext } from '@/context/auth-context'
import {
  useBoundedPaymentRefresh,
  PAYMENT_REFRESH_INTERVAL,
  PAYMENT_REFRESH_LIMIT,
} from '@/hooks/useBoundedPaymentRefresh'
import { usePaymentCompletion } from '@/hooks/usePaymentCompletion'
import { accountKeys } from '@/hooks/useAccounts'
import { historyKeys } from '@/config/history-keys'
import { payment } from '@/test/payments'
import type { User } from '@/schemas/auth'
const owner: User = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'A',
  lastName: 'Customer',
  email: 'customer@example.test',
  role: 'CUSTOMER',
  status: 'ACTIVE',
  createdAt: payment.createdAt,
}
function environment() {
  let user: User | null = owner
  const cache = new QueryClient()
  function Wrapper({ children }: PropsWithChildren) {
    return (
      <QueryClientProvider client={cache}>
        <AuthContext.Provider
          value={{ user, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
        >
          {children}
        </AuthContext.Provider>
      </QueryClientProvider>
    )
  }
  return {
    cache,
    Wrapper,
    session: (next: User | null) => {
      user = next
    },
  }
}
beforeEach(() => vi.useFakeTimers())
afterEach(() => {
  cleanup()
  vi.useRealTimers()
})
it('caps automatic reads at twelve and leaves manual refresh available', async () => {
  const env = environment()
  const read = vi.fn().mockResolvedValue(undefined)
  const { result } = renderHook(
    () => useBoundedPaymentRefresh('payment', true, false, false, read),
    { wrapper: env.Wrapper },
  )
  for (let i = 0; i < PAYMENT_REFRESH_LIMIT; i++)
    await act(() => vi.advanceTimersByTimeAsync(PAYMENT_REFRESH_INTERVAL))
  expect(read).toHaveBeenCalledTimes(12)
  expect(result.current.paused).toBe(true)
  await act(() => vi.advanceTimersByTimeAsync(120000))
  expect(read).toHaveBeenCalledTimes(12)
  await read()
  expect(read).toHaveBeenCalledTimes(13)
})
it('stops after completion and cleans up on unmount', async () => {
  const env = environment(),
    read = vi.fn().mockResolvedValue(undefined)
  const view = renderHook(
    ({ waiting }) => useBoundedPaymentRefresh('payment', waiting, false, false, read),
    { wrapper: env.Wrapper, initialProps: { waiting: true } },
  )
  await act(() => vi.advanceTimersByTimeAsync(5000))
  expect(read).toHaveBeenCalledTimes(1)
  view.rerender({ waiting: false })
  await act(() => vi.advanceTimersByTimeAsync(30000))
  expect(read).toHaveBeenCalledTimes(1)
  view.unmount()
  await act(() => vi.advanceTimersByTimeAsync(30000))
  expect(read).toHaveBeenCalledTimes(1)
})
it('does not poll while busy or failed and stops after callback rejection', async () => {
  const env = environment(),
    read = vi.fn().mockRejectedValue(new Error('unavailable'))
  const view = renderHook(
    ({ busy, failed }) => useBoundedPaymentRefresh('payment', true, busy, failed, read),
    { wrapper: env.Wrapper, initialProps: { busy: true, failed: false } },
  )
  await act(() => vi.advanceTimersByTimeAsync(10000))
  expect(read).not.toHaveBeenCalled()
  view.rerender({ busy: false, failed: true })
  await act(() => vi.advanceTimersByTimeAsync(10000))
  expect(read).not.toHaveBeenCalled()
  view.rerender({ busy: false, failed: false })
  await act(() => vi.advanceTimersByTimeAsync(5000))
  expect(read).toHaveBeenCalledTimes(1)
  expect(view.result.current.paused).toBe(true)
})
it('cancels the old actor timer on logout or role switch', async () => {
  const env = environment(),
    read = vi.fn().mockResolvedValue(undefined)
  const view = renderHook(() => useBoundedPaymentRefresh('payment', true, false, false, read), {
    wrapper: env.Wrapper,
  })
  env.session(null)
  view.rerender()
  await act(() => vi.advanceTimersByTimeAsync(10000))
  expect(read).not.toHaveBeenCalled()
  env.session({ ...owner, role: 'ADMIN' })
  view.rerender()
  await act(() => vi.advanceTimersByTimeAsync(10000))
  expect(read).not.toHaveBeenCalled()
})
it('a different resource receives a separate bounded read budget', async () => {
  const env = environment(),
    read = vi.fn().mockResolvedValue(undefined)
  const view = renderHook(
    ({ resource }) => useBoundedPaymentRefresh(resource, true, false, false, read),
    { wrapper: env.Wrapper, initialProps: { resource: 'first' } },
  )
  for (let i = 0; i < 12; i++) await act(() => vi.advanceTimersByTimeAsync(5000))
  view.rerender({ resource: 'second' })
  expect(view.result.current.attempts).toBe(0)
  await act(() => vi.advanceTimersByTimeAsync(5000))
  expect(read).toHaveBeenCalledTimes(13)
})
it('invalidates financial reads once per confirmed payment without touching another owner', () => {
  const env = environment()
  const own = accountKeys.list(owner.id),
    other = accountKeys.list(payment.destinationAccountId)
  env.cache.setQueryData(own, [])
  env.cache.setQueryData(other, [])
  const invalidate = vi.spyOn(env.cache, 'invalidateQueries')
  const pending = {
    ...payment,
    status: 'PENDING' as const,
    completedAt: null,
    lifecycleStatus: 'UNDER_REVIEW' as const,
  }
  const view = renderHook(({ records }) => usePaymentCompletion(records), {
    wrapper: env.Wrapper,
    initialProps: { records: [pending] as (typeof payment)[] },
  })
  expect(invalidate).not.toHaveBeenCalled()
  view.rerender({ records: [payment] })
  expect(invalidate).toHaveBeenCalledTimes(2)
  expect(invalidate).toHaveBeenCalledWith({ queryKey: accountKeys.all(owner.id) })
  expect(invalidate).toHaveBeenCalledWith({ queryKey: historyKeys.transactions(owner.id) })
  expect(env.cache.getQueryState(own)?.isInvalidated).toBe(true)
  expect(env.cache.getQueryState(other)?.isInvalidated).toBe(false)
  view.rerender({ records: [{ ...payment }] })
  expect(invalidate).toHaveBeenCalledTimes(2)
})
it('does not treat rejected payments as completed or refresh after logout', () => {
  const env = environment()
  const invalidate = vi.spyOn(env.cache, 'invalidateQueries')
  const rejected = {
    ...payment,
    status: 'REJECTED' as const,
    completedAt: null,
    failureCode: 'INSUFFICIENT_FUNDS',
  }
  const view = renderHook(({ records }) => usePaymentCompletion(records), {
    wrapper: env.Wrapper,
    initialProps: { records: [rejected] as (typeof payment)[] },
  })
  expect(invalidate).not.toHaveBeenCalled()
  env.session(null)
  view.rerender({ records: [payment] })
  expect(invalidate).not.toHaveBeenCalled()
})

it('ignores a late refresh failure from the previous session of the same actor', async () => {
  const env = environment()
  let reject!: (error: Error) => void
  const read = vi
    .fn()
    .mockImplementationOnce(
      () =>
        new Promise<void>((_, fail) => {
          reject = fail
        }),
    )
    .mockResolvedValue(undefined)
  const view = renderHook(() => useBoundedPaymentRefresh('payment', true, false, false, read), {
    wrapper: env.Wrapper,
  })
  await act(() => vi.advanceTimersByTimeAsync(5000))
  env.session({ ...owner })
  view.rerender()
  await act(async () => {
    reject(new Error('old session'))
    await Promise.resolve()
  })
  expect(view.result.current.paused).toBe(false)
  await act(() => vi.advanceTimersByTimeAsync(5000))
  expect(read).toHaveBeenCalledTimes(2)
})
