import { render, screen, waitFor, within, act, fireEvent } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ThemeProvider } from '@mui/material/styles'
import { AxiosError } from 'axios'
import { beforeEach, afterEach, expect, it, vi } from 'vitest'
import axe from 'axe-core'
import App from '@/App'
import { AuthContext } from '@/context/auth-context'
import { fraudReviewsApi } from '@/api/fraud-reviews'
import { accountsApi } from '@/api/accounts'
import { reviewKeys } from '@/config/review-keys'
import { adminKeys } from '@/config/admin-keys'
import { investigation, review, audit } from '@/test/fraud-reviews'
import { historyPage } from '@/test/history'
import { theme } from '@/theme/theme'
import { setViewport } from '@/test/viewport'
import type { User } from '@/schemas/auth'
vi.mock('@/api/fraud-reviews', () => ({
  fraudReviewsApi: { get: vi.fn(), list: vi.fn(), audits: vi.fn(), decide: vi.fn() },
}))
vi.mock('@/api/accounts', () => ({ accountsApi: { list: vi.fn() } }))
const owner: User = {
  id: '550e8400-e29b-41d4-a716-446655440000',
  firstName: 'A',
  lastName: 'Admin',
  email: 'admin@example.test',
  role: 'ADMIN',
  status: 'ACTIVE',
  createdAt: review.createdAt,
}
const detailPath = `/admin/fraud-reviews/${review.id}`
// A label and value row, matched by its combined "Label: value" text.
const row = (text: string) => (_: string, el: Element | null) =>
  !!el?.hasAttribute('data-detail') && el.textContent === text
const detail = (text: string) => screen.getByText(row(text))
const findDetail = (text: string) => screen.findByText(row(text))
function setup(path = detailPath, initial: User | null = owner) {
  const cache = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  })
  let user = initial
  const tree = () => (
    <ThemeProvider theme={theme}>
      <QueryClientProvider client={cache}>
        <AuthContext.Provider
          value={{ user, busy: false, expired: false, login: vi.fn(), logout: vi.fn() }}
        >
          <MemoryRouter initialEntries={[path]}>
            <App />
          </MemoryRouter>
        </AuthContext.Provider>
      </QueryClientProvider>
    </ThemeProvider>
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
function denied(status: number) {
  return new AxiosError('SECRET', '', undefined, undefined, {
    status,
    statusText: '',
    data: { message: 'PRIVATE DATA' },
    headers: {},
    config: {} as never,
  })
}
async function confirm(action = 'approval', reason = 'Original evidence reviewed') {
  const user = userEvent.setup()
  await user.click(
    await screen.findByRole('button', {
      name: action === 'approval' ? 'Approve review' : 'Reject review',
    }),
  )
  await user.type(screen.getByLabelText('Decision justification'), reason)
  await user.click(screen.getByRole('button', { name: `Confirm ${action}` }))
  return user
}
beforeEach(() => {
  sessionStorage.clear()
  vi.resetAllMocks()
  setViewport(1280)
  vi.mocked(fraudReviewsApi.get).mockResolvedValue(investigation)
  vi.mocked(fraudReviewsApi.list).mockResolvedValue(historyPage([review]))
  vi.mocked(fraudReviewsApi.audits).mockResolvedValue(historyPage([audit]))
  vi.mocked(fraudReviewsApi.decide).mockResolvedValue({
    reviewId: review.id,
    paymentId: review.paymentId,
    status: 'APPROVED',
    paymentStatus: 'PENDING',
    replayed: false,
  })
  vi.mocked(accountsApi.list).mockResolvedValue([])
})
afterEach(() => sessionStorage.clear())
it.each(['/admin/fraud-reviews', detailPath, '/admin/audit-logs'])(
  'protects guest route %s',
  async (path) => {
    setup(path, null)
    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeVisible()
    expect(fraudReviewsApi.get).not.toHaveBeenCalled()
    expect(fraudReviewsApi.list).not.toHaveBeenCalled()
    expect(fraudReviewsApi.audits).not.toHaveBeenCalled()
  },
)
it.each(['/admin/fraud-reviews', detailPath, '/admin/audit-logs'])(
  'denies customer route %s',
  async (path) => {
    setup(path, { ...owner, role: 'CUSTOMER' })
    expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeVisible()
    expect(fraudReviewsApi.get).not.toHaveBeenCalled()
    expect(fraudReviewsApi.list).not.toHaveBeenCalled()
    expect(fraudReviewsApi.audits).not.toHaveBeenCalled()
  },
)
it('shows original assessment, precise money and independent lifecycle states', async () => {
  vi.mocked(fraudReviewsApi.get).mockResolvedValue({
    ...investigation,
    payment: { ...investigation.payment, amount: 9999999999999999999n },
    review: { ...review, amount: 9999999999999999999n },
    assessment: { ...investigation.assessment, senderBalanceSnapshot: 9999999999999999999n },
  })
  setup()
  expect(await findDetail('Fraud probability: 90%')).toBeVisible()
  expect(detail('Decision threshold: 25%')).toBeVisible()
  expect(detail('Model version: verified-test-model')).toBeVisible()
  expect(detail('Execution: No execution intent')).toBeVisible()
  expect(screen.getAllByText(/€99,999,999,999,999,999.99/).length).toBeGreaterThan(0)
})
it('validates justification before confirming and does not equate approval with completion', async () => {
  setup()
  const user = userEvent.setup()
  await user.click(await screen.findByRole('button', { name: 'Approve review' }))
  await user.click(screen.getByRole('button', { name: 'Confirm approval' }))
  expect(await screen.findByText('Justification is required')).toBeVisible()
  await waitFor(() => expect(screen.getByLabelText('Decision justification')).toHaveFocus())
  expect(fraudReviewsApi.decide).not.toHaveBeenCalled()
  await user.type(screen.getByLabelText('Decision justification'), '  Evidence reviewed  ')
  await user.click(screen.getByRole('button', { name: 'Confirm approval' }))
  expect(
    await screen.findByText(
      /Review decision recorded: APPROVED. Payment status at response: PENDING/,
    ),
  ).toBeVisible()
  expect(fraudReviewsApi.decide).toHaveBeenCalledWith(
    review.id,
    review.paymentId,
    'approve',
    'Evidence reviewed',
  )
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  await waitFor(() => expect(screen.getByRole('status')).toHaveFocus())
})
it('confirms rejection through its own irreversible dialog', async () => {
  vi.mocked(fraudReviewsApi.decide).mockResolvedValue({
    reviewId: review.id,
    paymentId: review.paymentId,
    status: 'REJECTED',
    paymentStatus: 'REJECTED',
    replayed: false,
  })
  setup()
  await confirm('rejection')
  expect(await screen.findByText(/Review decision recorded: REJECTED/)).toBeVisible()
  expect(fraudReviewsApi.decide).toHaveBeenCalledWith(
    review.id,
    review.paymentId,
    'reject',
    'Original evidence reviewed',
  )
})
it('prevents concurrent clicks and invalidates only the owning admin caches', async () => {
  let resolve!: (v: Awaited<ReturnType<typeof fraudReviewsApi.decide>>) => void
  vi.mocked(fraudReviewsApi.decide).mockImplementation(
    () =>
      new Promise((r) => {
        resolve = r
      }),
  )
  const { cache } = setup()
  const invalidate = vi.spyOn(cache, 'invalidateQueries')
  await confirm()
  const button = await screen.findByRole('button', { name: 'Saving decision…' })
  expect(button).toBeDisabled()
  fireEvent.click(button)
  expect(fraudReviewsApi.decide).toHaveBeenCalledTimes(1)
  await act(async () => {
    resolve({
      reviewId: review.id,
      paymentId: review.paymentId,
      status: 'APPROVED',
      paymentStatus: 'PENDING',
      replayed: false,
    })
    await Promise.resolve()
  })
  await waitFor(() =>
    expect(invalidate).toHaveBeenCalledWith({ queryKey: reviewKeys.root(owner.id) }),
  )
  expect(invalidate).toHaveBeenCalledWith({ queryKey: adminKeys.payments(owner.id) })
})
it('retains the original action and reason across uncertainty, refresh and audit navigation', async () => {
  vi.mocked(fraudReviewsApi.decide).mockRejectedValueOnce(denied(503)).mockResolvedValueOnce({
    reviewId: review.id,
    paymentId: review.paymentId,
    status: 'APPROVED',
    paymentStatus: 'PENDING',
    replayed: true,
  })
  setup()
  await confirm()
  expect(await screen.findByText(/Decision outcome uncertain/)).toBeVisible()
  const user = userEvent.setup()
  await user.click(screen.getByRole('button', { name: 'Refresh investigation' }))
  expect(screen.getByText(/Decision outcome uncertain/)).toBeVisible()
  await user.click(screen.getByRole('link', { name: 'View correlated audit history' }))
  await screen.findByRole('list', { name: 'Audit records' })
  await user.click(screen.getByRole('link', { name: 'Investigate review' }))
  expect(await screen.findByText(/Decision outcome uncertain/)).toBeVisible()
  await user.click(screen.getByRole('button', { name: 'Retry original decision' }))
  expect(await screen.findByText(/Review decision recorded: APPROVED/)).toBeVisible()
  expect(fraudReviewsApi.decide).toHaveBeenCalledTimes(2)
  expect(vi.mocked(fraudReviewsApi.decide).mock.calls[1]).toEqual(
    vi.mocked(fraudReviewsApi.decide).mock.calls[0],
  )
})
it('handles conflict safely without revealing backend error details or retrying', async () => {
  vi.mocked(fraudReviewsApi.decide).mockRejectedValue(denied(409))
  setup()
  await confirm()
  expect(await screen.findByText(/Decision conflict/)).toBeVisible()
  expect(screen.queryByRole('button', { name: 'Retry original decision' })).not.toBeInTheDocument()
  expect(screen.queryByText(/SECRET|PRIVATE DATA/)).not.toBeInTheDocument()
  expect(fraudReviewsApi.decide).toHaveBeenCalledTimes(1)
})
it('isolates investigation cache and decision state across administrators', async () => {
  vi.mocked(fraudReviewsApi.decide).mockRejectedValue(denied(401))
  const view = setup()
  await confirm()
  await screen.findByText(/Decision outcome uncertain/)
  view.session({ ...owner, id: audit.id })
  expect(screen.queryByText(/Decision outcome uncertain/)).not.toBeInTheDocument()
  await waitFor(() =>
    expect(view.cache.getQueryData(reviewKeys.detail(audit.id, review.id))).toBeDefined(),
  )
  view.session(owner)
  expect(await screen.findByText(/Decision outcome uncertain/)).toBeVisible()
  expect(fraudReviewsApi.decide).toHaveBeenCalledTimes(1)
})
it('blocks replacement after reload with only an actor-scoped boolean marker', async () => {
  sessionStorage.setItem(`securepay.review.unresolved.${owner.id}.${review.id}`, '1')
  setup()
  expect(await screen.findByText(/unresolved after reload/)).toBeVisible()
  expect(await screen.findByRole('button', { name: 'Approve review' })).toBeDisabled()
  expect(screen.queryByRole('button', { name: 'Retry original decision' })).not.toBeInTheDocument()
  expect(sessionStorage.getItem(`securepay.review.unresolved.${owner.id}.${review.id}`)).toBe('1')
})
it('validates filters, resets page on apply/clear and paginates server results', async () => {
  vi.mocked(fraudReviewsApi.list).mockResolvedValue(historyPage([review], 0, 20, 40n))
  setup('/admin/fraud-reviews')
  await screen.findByRole('list', { name: 'Fraud reviews' })
  const user = userEvent.setup()
  await user.click(screen.getByRole('button', { name: 'Next page' }))
  await waitFor(() =>
    expect(fraudReviewsApi.list).toHaveBeenLastCalledWith(
      expect.anything(),
      1,
      20,
      expect.any(AbortSignal),
    ),
  )
  await user.type(screen.getByLabelText('Payment ID'), 'bad')
  await user.click(screen.getByRole('button', { name: 'Apply filters' }))
  expect(await screen.findByText('Enter a valid UUID')).toBeVisible()
  await user.clear(screen.getByLabelText('Payment ID'))
  await user.type(screen.getByLabelText('Payment ID'), review.paymentId)
  await user.click(screen.getByRole('button', { name: 'Apply filters' }))
  await waitFor(() =>
    expect(fraudReviewsApi.list).toHaveBeenLastCalledWith(
      expect.objectContaining({ paymentId: review.paymentId }),
      0,
      20,
      expect.any(AbortSignal),
    ),
  )
  await user.click(screen.getByRole('button', { name: 'Clear filters' }))
  await waitFor(() =>
    expect(fraudReviewsApi.list).toHaveBeenLastCalledWith(
      expect.objectContaining({ paymentId: '' }),
      0,
      20,
      expect.any(AbortSignal),
    ),
  )
})
it('renders correlated audit details and treats justification as plain text', async () => {
  vi.mocked(fraudReviewsApi.audits).mockResolvedValue(
    historyPage([
      {
        ...audit,
        action: 'REVIEW_REJECTED',
        actorType: 'USER',
        actorId: owner.id,
        actorRole: 'ADMIN',
        previousStatus: 'PENDING',
        newStatus: 'REJECTED',
        justification: '<script>PRIVATE_JUSTIFICATION</script>',
      },
    ]),
  )
  setup(`/admin/audit-logs?reviewId=${review.id}`)
  expect(await findDetail(`Source event ID: ${audit.sourceEventId}`)).toBeInTheDocument()
  expect(detail('Justification: <script>PRIVATE_JUSTIFICATION</script>')).toBeVisible()
  expect(document.querySelector('script')).toBeNull()
  expect(fraudReviewsApi.audits).toHaveBeenCalledWith(
    expect.objectContaining({ reviewId: review.id }),
    0,
    20,
    expect.any(AbortSignal),
  )
})
it.each([403, 404, 500])('renders safe request errors %s', async (status) => {
  vi.mocked(fraudReviewsApi.get).mockRejectedValue(denied(status))
  setup()
  expect(
    await screen.findByRole('alert', {
      name:
        status === 404
          ? 'Review unavailable'
          : status === 403
            ? 'Administrator access required'
            : 'Review data unavailable',
    }),
  ).toBeVisible()
  expect(screen.queryByText(/SECRET|PRIVATE DATA/)).not.toBeInTheDocument()
})
it('does not request malformed investigation IDs', async () => {
  setup('/admin/fraud-reviews/bad')
  expect(await screen.findByText('The review identifier is invalid.')).toBeVisible()
  expect(fraudReviewsApi.get).not.toHaveBeenCalled()
})
it('provides empty review and audit states', async () => {
  vi.mocked(fraudReviewsApi.list).mockResolvedValue(historyPage([]))
  const view = setup('/admin/fraud-reviews')
  expect(await screen.findByText('No reviews on this page')).toBeVisible()
  view.unmount()
  vi.mocked(fraudReviewsApi.audits).mockResolvedValue(historyPage([]))
  setup('/admin/audit-logs')
  expect(await screen.findByText('No audit records on this page')).toBeVisible()
})
it('has no detectable accessibility violations in mobile investigation and confirmation', async () => {
  setViewport(390)
  setup()
  await findDetail('Fraud probability: 90%')
  let result = await axe.run(document.body, { rules: { 'color-contrast': { enabled: false } } })
  expect(result.violations).toEqual([])
  await userEvent.setup().click(screen.getByRole('button', { name: 'Reject review' }))
  const dialog = screen.getByRole('dialog')
  await waitFor(() => expect(within(dialog).getByLabelText('Decision justification')).toHaveFocus())
  result = await axe.run(dialog, { rules: { 'color-contrast': { enabled: false } } })
  expect(result.violations).toEqual([])
  await userEvent.setup().keyboard('{Escape}')
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
})

it('applies supported audit filters and resets pagination', async () => {
  vi.mocked(fraudReviewsApi.audits).mockResolvedValue(historyPage([audit], 0, 20, 40n))
  setup('/admin/audit-logs')
  await screen.findByRole('list', { name: 'Audit records' })
  const user = userEvent.setup()
  await user.click(screen.getByRole('button', { name: 'Next page' }))
  await waitFor(() =>
    expect(fraudReviewsApi.audits).toHaveBeenLastCalledWith(
      expect.anything(),
      1,
      20,
      expect.any(AbortSignal),
    ),
  )
  await user.type(screen.getByLabelText('Actor ID'), owner.id)
  await user.click(screen.getByLabelText('Audit action'))
  await user.click(screen.getByRole('option', { name: 'REVIEW REJECTED' }))
  await user.click(screen.getByRole('button', { name: 'Apply filters' }))
  await waitFor(() =>
    expect(fraudReviewsApi.audits).toHaveBeenLastCalledWith(
      expect.objectContaining({ actorId: owner.id, action: 'REVIEW_REJECTED' }),
      0,
      20,
      expect.any(AbortSignal),
    ),
  )
  await user.click(screen.getByRole('button', { name: 'Clear filters' }))
  expect(screen.getByLabelText('Actor ID')).toHaveValue('')
  expect(screen.getByRole('combobox', { name: 'Audit action' })).toHaveTextContent('All')
})
it('keeps final review and held execution distinct and hides new decision buttons', async () => {
  vi.mocked(fraudReviewsApi.get).mockResolvedValue({
    ...investigation,
    justification: 'Original decision',
    review: {
      ...review,
      status: 'APPROVED',
      reviewerId: owner.id,
      decidedAt: review.createdAt,
      executionStage: 'HELD',
      workflowStage: 'TECHNICAL_HOLD',
    },
    execution: { stage: 'HELD', attempts: 5, nextAttemptAt: null, appliedAt: null },
  })
  setup()
  expect(await findDetail('Execution: HELD')).toBeVisible()
  expect(detail('Payment status: PENDING')).toBeVisible()
  expect(screen.queryByRole('button', { name: 'Approve review' })).not.toBeInTheDocument()
})
it('rejects invalid correlated audit URL filters without API access', async () => {
  setup('/admin/audit-logs?reviewId=bad')
  expect(await screen.findByText('Invalid audit filters')).toBeVisible()
  expect(fraudReviewsApi.audits).not.toHaveBeenCalled()
})
it('audits review queue and audit forms for accessible labels on mobile', async () => {
  setViewport(390)
  const first = setup('/admin/fraud-reviews')
  await screen.findByRole('list', { name: 'Fraud reviews' })
  let result = await axe.run(document.body, { rules: { 'color-contrast': { enabled: false } } })
  expect(result.violations).toEqual([])
  first.unmount()
  setup('/admin/audit-logs')
  await screen.findByRole('list', { name: 'Audit records' })
  result = await axe.run(document.body, { rules: { 'color-contrast': { enabled: false } } })
  expect(result.violations).toEqual([])
})

it('shows a safe financial rejection reason without changing original ML evidence', async () => {
  vi.mocked(fraudReviewsApi.get).mockResolvedValue({
    ...investigation,
    justification: 'Evidence reviewed',
    review: {
      ...review,
      status: 'REJECTED',
      reviewerId: owner.id,
      decidedAt: review.createdAt,
      paymentStatus: 'REJECTED',
      workflowStage: 'REJECTED',
      executionStage: 'DONE',
    },
    payment: { ...investigation.payment, status: 'REJECTED', failureCode: 'FRAUD_REVIEW_REJECTED' },
    execution: { stage: 'DONE', attempts: 0, nextAttemptAt: null, appliedAt: review.createdAt },
  })
  setup()
  expect(
    await screen.findByText(/An administrator rejected this payment after fraud review/),
  ).toBeVisible()
  expect(detail('Outcome: Review required')).toBeVisible()
  expect(detail('Execution: DONE')).toBeVisible()
})
