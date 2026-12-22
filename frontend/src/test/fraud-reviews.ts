import { payment } from '@/test/payments'
import type { ReviewSummary, ReviewDetails, AuditLog } from '@/schemas/fraud-review'
export const review: ReviewSummary = {
  id: '550e8400-e29b-41d4-a716-446655440010',
  paymentId: payment.id,
  assessmentId: '550e8400-e29b-41d4-a716-446655440010',
  status: 'PENDING',
  origin: 'LIVE',
  reviewerId: null,
  createdAt: payment.createdAt,
  decidedAt: null,
  amount: payment.amount,
  currency: 'EUR',
  paymentStatus: 'PENDING',
  workflowStage: 'REVIEW_REQUIRED',
  executionStage: null,
}
export const investigation: ReviewDetails = {
  review,
  justification: null,
  payment: { ...payment, status: 'PENDING', completedAt: null },
  assessment: {
    id: review.assessmentId,
    requestEventId: '550e8400-e29b-41d4-a716-446655440011',
    resultEventId: '550e8400-e29b-41d4-a716-446655440012',
    generation: 1,
    requestSchemaVersion: 2,
    policyVersion: 'test-policy',
    modelVersion: 'verified-test-model',
    outcome: 'REVIEW_REQUIRED',
    riskProbability: '0.900000',
    threshold: '0.250000',
    senderBalanceSnapshot: 10000n,
    recipientBalanceSnapshot: 0n,
    receivedAt: payment.createdAt,
    deadline: '2026-01-01T10:05:00Z',
  },
  execution: null,
}
export const audit: AuditLog = {
  id: '550e8400-e29b-41d4-a716-446655440013',
  reviewId: review.id,
  paymentId: payment.id,
  assessmentId: review.assessmentId,
  sourceEventId: investigation.assessment.resultEventId,
  action: 'REVIEW_CREATED',
  actorType: 'SYSTEM',
  actorId: null,
  actorRole: null,
  previousStatus: null,
  newStatus: 'PENDING',
  justification: null,
  recordedAt: payment.createdAt,
}
// Raw numeric JSON tokens allow transport tests to catch accidental Number coercion.
export function reviewJson(value: unknown) {
  return JSON.stringify(value, (_, v: unknown) =>
    typeof v === 'bigint' ? `__decimal:${v / 100n}.${(v % 100n).toString().padStart(2, '0')}` : v,
  )
    .replace(/"__decimal:([0-9.]+)"/g, '$1')
    .replace(/"(riskProbability|threshold)":"([0-9.]+)"/g, '"$1":$2')
}
export const blankReviews = {
  status: '' as const,
  paymentId: '',
  reviewerId: '',
  createdFrom: '',
  createdTo: '',
}
export const blankAudits = {
  reviewId: '',
  paymentId: '',
  actorId: '',
  action: '' as const,
  recordedFrom: '',
  recordedTo: '',
}
