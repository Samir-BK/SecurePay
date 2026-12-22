import { afterEach, expect, it, vi } from 'vitest'
import { parse } from 'lossless-json'
import { apiClient } from '@/api/client'
import { fraudReviewsApi } from '@/api/fraud-reviews'
import {
  reviewDetailsSchema,
  reviewDecisionSchema,
  reviewFiltersSchema,
  auditFiltersSchema,
  formatProbability,
} from '@/schemas/fraud-review'
import {
  investigation,
  review,
  audit,
  reviewJson,
  blankReviews,
  blankAudits,
} from '@/test/fraud-reviews'
const response = (data: unknown) => ({ data: reviewJson(data), status: 200, headers: {} })
const page = (content: unknown[]) => ({
  content,
  page: 0,
  size: 20,
  totalElements: content.length,
  totalPages: content.length ? 1 : 0,
})
afterEach(() => vi.restoreAllMocks())
it('reads exact maximum money and probability without Number conversion', async () => {
  const raw = {
    ...investigation,
    review: { ...review, amount: 9999999999999999999n },
    payment: { ...investigation.payment, amount: 9999999999999999999n },
    assessment: { ...investigation.assessment, senderBalanceSnapshot: 9999999999999999999n },
  }
  vi.spyOn(apiClient, 'get').mockResolvedValue(response(raw))
  const value = await fraudReviewsApi.get(review.id)
  expect(value.payment.amount).toBe(9999999999999999999n)
  expect(value.assessment.senderBalanceSnapshot).toBe(9999999999999999999n)
  expect(formatProbability(value.assessment.riskProbability)).toBe('90%')
  expect(formatProbability(value.assessment.threshold)).toBe('25%')
})
it('validates filters and sends only supported nonblank values with bounded pagination', async () => {
  const get = vi.spyOn(apiClient, 'get').mockResolvedValue(response(page([review])))
  await fraudReviewsApi.list({ ...blankReviews, status: 'PENDING' }, 0, 20)
  expect(get.mock.calls[0]?.[1]?.params).toEqual({ status: 'PENDING', page: 0, size: 20 })
  await expect(fraudReviewsApi.list({ ...blankReviews, paymentId: 'bad' }, 0, 20)).rejects.toThrow()
  await expect(fraudReviewsApi.list(blankReviews, 0, 101)).rejects.toThrow()
  expect(get).toHaveBeenCalledTimes(1)
})
it('reads correlated audits without leaking unused response properties', async () => {
  vi.spyOn(apiClient, 'get').mockResolvedValue(
    response(page([{ ...audit, databaseRole: 'private' }])),
  )
  const result = await fraudReviewsApi.audits({ ...blankAudits, reviewId: review.id }, 0, 20)
  expect(result.content[0]?.sourceEventId).toBe(audit.sourceEventId)
  expect(result.content[0]).not.toHaveProperty('databaseRole')
})
it('sends a normalized justification only; approval can still be PENDING', async () => {
  const post = vi.spyOn(apiClient, 'post').mockResolvedValue({
    ...response({
      reviewId: review.id,
      paymentId: review.paymentId,
      status: 'APPROVED',
      paymentStatus: 'PENDING',
      replayed: true,
    }),
    headers: { 'idempotent-replay': 'true' },
  })
  const result = await fraudReviewsApi.decide(
    review.id,
    review.paymentId,
    'approve',
    '  Original reason  ',
  )
  expect(result.paymentStatus).toBe('PENDING')
  expect(result.replayed).toBe(true)
  expect(post.mock.calls[0]?.[1]).toEqual({ justification: 'Original reason' })
})
it.each(['id', 'action', 'payment', 'header'])(
  'fails closed on decision %s mismatch',
  async (kind) => {
    const result = {
      reviewId: review.id,
      paymentId: review.paymentId,
      status: 'APPROVED',
      paymentStatus: 'PENDING',
      replayed: false,
    }
    vi.spyOn(apiClient, 'post').mockResolvedValue({
      ...response({
        ...result,
        ...(kind === 'id'
          ? { reviewId: audit.id }
          : kind === 'payment'
            ? { paymentId: audit.id }
            : kind === 'action'
              ? { status: 'REJECTED' }
              : {}),
      }),
      headers: { 'idempotent-replay': kind === 'header' ? 'true' : 'false' },
    })
    await expect(
      fraudReviewsApi.decide(review.id, review.paymentId, 'approve', 'Reason'),
    ).rejects.toThrow()
  },
)
it('rejects mismatched detail/page identities', async () => {
  vi.spyOn(apiClient, 'get').mockResolvedValue(
    response({ ...investigation, review: { ...review, id: audit.id } }),
  )
  await expect(fraudReviewsApi.get(review.id)).rejects.toThrow()
  vi.spyOn(apiClient, 'get').mockResolvedValue(response({ ...page([review]), page: 1 }))
  await expect(fraudReviewsApi.list(blankReviews, 0, 20)).rejects.toThrow()
})
it('preserves explicit legacy null snapshots and rejects missing v2 evidence', () => {
  const legacy = {
    ...investigation,
    assessment: {
      ...investigation.assessment,
      requestSchemaVersion: 1,
      senderBalanceSnapshot: null,
      recipientBalanceSnapshot: null,
      threshold: null,
    },
  }
  expect(reviewDetailsSchema.parse(parse(reviewJson(legacy))).assessment.threshold).toBeNull()
  expect(() =>
    reviewDetailsSchema.parse(
      parse(
        reviewJson({ ...legacy, assessment: { ...legacy.assessment, requestSchemaVersion: 2 } }),
      ),
    ),
  ).toThrow()
  expect(formatProbability(null)).toMatch(/Not supplied/)
})
it.each(['', ' \n\t', 'x'.repeat(2001)])('validates mandatory justification length', (value) => {
  expect(reviewDecisionSchema.safeParse({ justification: value }).success).toBe(false)
})
it('matches Java whitespace normalization and preserves internal whitespace', () => {
  expect(
    reviewDecisionSchema.parse({ justification: '  Case  Sensitive \u2000' }).justification,
  ).toBe('Case  Sensitive')
  expect(reviewDecisionSchema.parse({ justification: '\u00a0' }).justification).toBe('\u00a0')
})
it('validates UUID/date ranges and audit enum values', () => {
  expect(
    reviewFiltersSchema.safeParse({
      ...blankReviews,
      createdFrom: '2026-01-02T00:00:00Z',
      createdTo: '2026-01-01T00:00:00Z',
    }).success,
  ).toBe(false)
  expect(
    auditFiltersSchema.safeParse({ ...blankAudits, recordedFrom: '0000-01-01T00:00:00Z' }).success,
  ).toBe(false)
  expect(auditFiltersSchema.safeParse({ ...blankAudits, action: 'DELETE' }).success).toBe(false)
})

it('validates fractional-second ranges without millisecond rounding', () => {
  const from = '2026-01-01T00:00:00.000001Z',
    to = '2026-01-01T00:00:00.000002Z'
  expect(
    reviewFiltersSchema.safeParse({ ...blankReviews, createdFrom: from, createdTo: to }).success,
  ).toBe(true)
  expect(
    reviewFiltersSchema.safeParse({ ...blankReviews, createdFrom: to, createdTo: from }).success,
  ).toBe(false)
  expect(
    auditFiltersSchema.safeParse({
      ...blankAudits,
      recordedFrom: '2026-01-01T01:00:00.000001+01:00',
      recordedTo: to,
    }).success,
  ).toBe(true)
  expect(
    auditFiltersSchema.safeParse({
      ...blankAudits,
      recordedFrom: '2026-01-01T00:00:00.1234567890Z',
    }).success,
  ).toBe(false)
})

it('reports malformed date ranges as validation errors without throwing', () => {
  expect(
    reviewFiltersSchema.safeParse({
      ...blankReviews,
      createdFrom: 'not-a-date',
      createdTo: '2026-01-01T00:00:00Z',
    }).success,
  ).toBe(false)
  expect(
    auditFiltersSchema.safeParse({
      ...blankAudits,
      recordedFrom: '2026-01-01T00:00:00Z',
      recordedTo: 'bad',
    }).success,
  ).toBe(false)
})
