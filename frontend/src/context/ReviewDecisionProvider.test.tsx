import { render, screen, act, waitFor } from '@testing-library/react'
import { useLayoutEffect } from 'react'
import { beforeEach, expect, it, vi } from 'vitest'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { AxiosError } from 'axios'
import { AuthContext } from '@/context/auth-context'
import { ReviewDecisionProvider } from '@/context/ReviewDecisionProvider'
import { useReviewDecision } from '@/hooks/useReviewDecision'
import { fraudReviewsApi } from '@/api/fraud-reviews'
import { review, audit } from '@/test/fraud-reviews'
import type { User } from '@/schemas/auth'
vi.mock('@/api/fraud-reviews', () => ({ fraudReviewsApi: { decide: vi.fn() } }))
const owner: User = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'A',
  lastName: 'Admin',
  email: 'admin@example.test',
  role: 'ADMIN',
  status: 'ACTIVE',
  createdAt: review.createdAt,
}
const proposal = {
  reviewId: review.id,
  paymentId: review.paymentId,
  action: 'approve' as const,
  justification: 'Original reason',
}
const result = {
  reviewId: review.id,
  paymentId: review.paymentId,
  status: 'APPROVED' as const,
  paymentStatus: 'PENDING' as const,
  replayed: true,
}
let control!: ReturnType<typeof useReviewDecision>
function Probe() {
  const value = useReviewDecision()
  useLayoutEffect(() => {
    control = value
  }, [value])
  const intent = value.get(review.id)
  return <p>{intent?.phase ?? 'No private state'}</p>
}
function setup() {
  let user: User | null = owner
  const cache = new QueryClient()
  const tree = () => (
    <QueryClientProvider client={cache}>
      <AuthContext.Provider
        value={{ user, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
      >
        <ReviewDecisionProvider>
          <Probe />
        </ReviewDecisionProvider>
      </AuthContext.Provider>
    </QueryClientProvider>
  )
  const view = render(tree())
  return {
    ...view,
    cache,
    session: (next: User | null) => {
      user = next
      view.rerender(tree())
    },
  }
}
beforeEach(() => {
  sessionStorage.clear()
  vi.resetAllMocks()
})
it('locks synchronously before two concurrent confirms can send', async () => {
  let resolve!: (v: typeof result) => void
  vi.mocked(fraudReviewsApi.decide).mockImplementation(
    () =>
      new Promise((r) => {
        resolve = r
      }),
  )
  setup()
  let first!: Promise<void>
  await act(async () => {
    first = control.confirm(proposal)
    await control.confirm({ ...proposal, justification: 'Replacement' })
  })
  expect(fraudReviewsApi.decide).toHaveBeenCalledTimes(1)
  expect(fraudReviewsApi.decide).toHaveBeenCalledWith(
    review.id,
    review.paymentId,
    'approve',
    'Original reason',
  )
  await act(async () => {
    resolve(result)
    await first
  })
  expect(screen.getByText('settled')).toBeVisible()
})
it('retains the original payload through logout and same-actor re-login without leaking it', async () => {
  vi.mocked(fraudReviewsApi.decide)
    .mockRejectedValueOnce(new Error('network'))
    .mockResolvedValueOnce(result)
  const view = setup()
  await act(() => control.confirm(proposal))
  view.session(null)
  expect(screen.getByText('No private state')).toBeVisible()
  view.session({ ...owner, id: audit.id })
  expect(control.get(review.id)).toBeUndefined()
  expect(control.lost(review.id)).toBe(false)
  view.session({ ...owner })
  expect(screen.getByText('uncertain')).toBeVisible()
  await act(() => control.retry(review.id))
  expect(vi.mocked(fraudReviewsApi.decide).mock.calls[1]).toEqual(
    vi.mocked(fraudReviewsApi.decide).mock.calls[0],
  )
  expect(screen.getByText('settled')).toBeVisible()
})
it('does not invalidate a new session when an old request finishes', async () => {
  let resolve!: (v: typeof result) => void
  vi.mocked(fraudReviewsApi.decide).mockImplementation(
    () =>
      new Promise((r) => {
        resolve = r
      }),
  )
  const view = setup()
  const invalidate = vi.spyOn(view.cache, 'invalidateQueries')
  let first!: Promise<void>
  await act(async () => {
    first = control.confirm(proposal)
    await Promise.resolve()
  })
  await waitFor(() => expect(fraudReviewsApi.decide).toHaveBeenCalledTimes(1))
  view.session({ ...owner, id: audit.id })
  await act(async () => {
    resolve(result)
    await first
  })
  expect(invalidate).not.toHaveBeenCalled()
  expect(control.get(review.id)).toBeUndefined()
  expect(screen.getByText('No private state')).toBeVisible()
})
it('stores only a boolean recovery marker; reload cannot recreate a payload', async () => {
  vi.mocked(fraudReviewsApi.decide).mockRejectedValue(new Error('network'))
  const view = setup()
  await act(() => control.confirm(proposal))
  expect(sessionStorage.getItem(`securepay.review.unresolved.${owner.id}.${review.id}`)).toBe('1')
  expect(JSON.stringify(sessionStorage)).not.toContain('Original reason')
  view.unmount()
  setup()
  expect(control.lost(review.id)).toBe(true)
  await act(() => control.confirm({ ...proposal, action: 'reject' }))
  expect(fraudReviewsApi.decide).toHaveBeenCalledTimes(1)
})
it('does not automatically retry conflicts or allow replacement decisions', async () => {
  vi.mocked(fraudReviewsApi.decide).mockRejectedValue(
    new AxiosError('secret', '', undefined, undefined, {
      status: 409,
      data: {},
      headers: {},
      statusText: '',
      config: {} as never,
    }),
  )
  setup()
  await act(() => control.confirm(proposal))
  expect(screen.getByText('conflict')).toBeVisible()
  await act(() => control.retry(review.id))
  await act(() => control.confirm({ ...proposal, action: 'reject' }))
  expect(fraudReviewsApi.decide).toHaveBeenCalledTimes(1)
})
