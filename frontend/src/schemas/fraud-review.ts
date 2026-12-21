import { z } from 'zod'
import { isLosslessNumber } from 'lossless-json'
import { accountIdSchema } from '@/schemas/identifiers'
import { paymentAmountSchema, paymentSchema } from '@/schemas/payment'
import { parseBalance } from '@/utils/money'
const instant = z.iso.datetime({ offset: true })
export const reviewStatusSchema = z.enum(['PENDING', 'APPROVED', 'REJECTED'])
const executionStage = z.enum(['READY', 'RUNNING', 'HELD', 'DONE'])
const integer = z
  .custom<import('lossless-json').LosslessNumber>(isLosslessNumber)
  .transform((v, ctx) => {
    if (!/^(0|[1-9]\d*)$/.test(v.value) || BigInt(v.value) > 2147483647n) {
      ctx.addIssue({ code: 'custom', message: 'Invalid integer' })
      return z.NEVER
    }
    return Number(v.value)
  })
const balance = z
  .custom<import('lossless-json').LosslessNumber>(isLosslessNumber)
  .transform((v, ctx) => {
    try {
      return parseBalance(v.value)
    } catch {
      ctx.addIssue({ code: 'custom', message: 'Invalid snapshot' })
      return z.NEVER
    }
  })
const probability = z
  .custom<import('lossless-json').LosslessNumber>(isLosslessNumber)
  .transform((v, ctx) => {
    if (!/^(0(?:\.\d{1,6})?|1(?:\.0{1,6})?)$/.test(v.value)) {
      ctx.addIssue({ code: 'custom', message: 'Invalid probability' })
      return z.NEVER
    }
    return v.value
  })
export const reviewSummarySchema = z
  .object({
    id: accountIdSchema,
    paymentId: accountIdSchema,
    assessmentId: accountIdSchema,
    status: reviewStatusSchema,
    origin: z.enum(['LIVE', 'BACKFILL']),
    reviewerId: accountIdSchema.nullable(),
    createdAt: instant,
    decidedAt: instant.nullable(),
    amount: paymentAmountSchema,
    currency: z.literal('EUR'),
    paymentStatus: z.enum(['PENDING', 'COMPLETED', 'REJECTED']),
    workflowStage: z.enum([
      'AWAITING_ASSESSMENT',
      'ASSESSMENT_RETRY_WAIT',
      'REVIEW_REQUIRED',
      'TECHNICAL_HOLD',
      'ELIGIBILITY_HOLD',
      'POST_RETRY_WAIT',
      'COMPLETED',
      'REJECTED',
    ]),
    executionStage: executionStage.nullable(),
  })
  .refine(
    (v) =>
      v.status === 'PENDING'
        ? v.reviewerId === null && v.decidedAt === null
        : v.reviewerId !== null && v.decidedAt !== null,
    'Invalid review decision',
  )
export const reviewDetailsSchema = z
  .object({
    review: reviewSummarySchema,
    justification: z.string().nullable(),
    payment: paymentSchema,
    assessment: z
      .object({
        id: accountIdSchema,
        requestEventId: accountIdSchema,
        resultEventId: accountIdSchema,
        generation: integer.refine((v) => v > 0),
        requestSchemaVersion: integer.refine((v) => v === 1 || v === 2),
        policyVersion: z.string().min(1),
        modelVersion: z.string().min(1),
        outcome: z.literal('REVIEW_REQUIRED'),
        riskProbability: probability,
        threshold: probability.nullable(),
        senderBalanceSnapshot: balance.nullable(),
        recipientBalanceSnapshot: balance.nullable(),
        receivedAt: instant,
        deadline: instant,
      })
      .refine(
        (v) =>
          v.requestSchemaVersion === 1
            ? v.senderBalanceSnapshot === null && v.recipientBalanceSnapshot === null
            : v.senderBalanceSnapshot !== null &&
              v.recipientBalanceSnapshot !== null &&
              v.threshold !== null,
        'Invalid snapshot version',
      ),
    execution: z
      .object({
        stage: executionStage,
        attempts: integer.refine((v) => v <= 5),
        nextAttemptAt: instant.nullable(),
        appliedAt: instant.nullable(),
      })
      .nullable(),
  })
  .refine(
    (v) =>
      v.review.paymentId === v.payment.id &&
      v.review.assessmentId === v.assessment.id &&
      v.review.paymentStatus === v.payment.status &&
      v.review.amount === v.payment.amount &&
      v.review.executionStage === (v.execution?.stage ?? null) &&
      (v.review.status === 'PENDING'
        ? v.justification === null
        : v.justification !== null && stripJustification(v.justification).length > 0),
    'Investigation correlation mismatch',
  )
export const decisionResponseSchema = z.object({
  reviewId: accountIdSchema,
  paymentId: accountIdSchema,
  status: z.enum(['APPROVED', 'REJECTED']),
  paymentStatus: z.enum(['PENDING', 'COMPLETED', 'REJECTED']),
  replayed: z.boolean(),
})
export const auditActionSchema = z.enum([
  'REVIEW_CREATED',
  'REVIEW_BACKFILLED',
  'REVIEW_APPROVED',
  'REVIEW_REJECTED',
])
export const auditSchema = z.object({
  id: accountIdSchema,
  reviewId: accountIdSchema,
  paymentId: accountIdSchema,
  assessmentId: accountIdSchema,
  sourceEventId: accountIdSchema,
  action: auditActionSchema,
  actorType: z.enum(['SYSTEM', 'MIGRATION', 'USER']),
  actorId: accountIdSchema.nullable(),
  actorRole: z.literal('ADMIN').nullable(),
  previousStatus: reviewStatusSchema.nullable(),
  newStatus: reviewStatusSchema,
  justification: z.string().nullable(),
  recordedAt: instant,
})
// Match Java String.strip(), including its deliberate NBSP exclusion.
export function stripJustification(value: string) {
  const whitespace = (c: number) =>
    (c >= 9 && c <= 13) ||
    (c >= 28 && c <= 32) ||
    c === 0x1680 ||
    (c >= 0x2000 && c <= 0x2006) ||
    (c >= 0x2008 && c <= 0x200a) ||
    c === 0x2028 ||
    c === 0x2029 ||
    c === 0x205f ||
    c === 0x3000
  let start = 0,
    end = value.length
  while (start < end && whitespace(value.charCodeAt(start))) start++
  while (end > start && whitespace(value.charCodeAt(end - 1))) end--
  return value.slice(start, end)
}
export const reviewDecisionSchema = z.object({
  justification: z
    .string()
    .transform(stripJustification)
    .pipe(z.string().min(1, 'Justification is required').max(2000, 'Use at most 2,000 characters')),
})
const optionalId = z
  .string()
  .trim()
  .refine((v) => v === '' || accountIdSchema.safeParse(v).success, 'Enter a valid UUID')
const fraction = (value: string) => /\.(\d+)(?:Z|[+-]\d{2}:\d{2})$/.exec(value)?.[1] ?? ''
function instantNanos(value: string) {
  // Date handles the timezone/whole milliseconds; retain the remaining decimal digits exactly.
  return BigInt(Date.parse(value)) * 1000000n + BigInt(fraction(value).slice(3).padEnd(6, '0'))
}
const optionalDate = z
  .string()
  .trim()
  .refine(
    (v) =>
      v === '' ||
      (instant.safeParse(v).success &&
        fraction(v).length <= 9 &&
        new Date(v).getUTCFullYear() >= 1 &&
        new Date(v).getUTCFullYear() <= 9999),
    'Enter an ISO-8601 instant in UTC years 0001–9999',
  )
function orderedRange(from: string, to: string) {
  // Field validation owns malformed dates; do not throw while an object refinement runs.
  return (
    !from ||
    !to ||
    !optionalDate.safeParse(from).success ||
    !optionalDate.safeParse(to).success ||
    instantNanos(from) < instantNanos(to)
  )
}
export const reviewFiltersSchema = z
  .object({
    status: z.union([reviewStatusSchema, z.literal('')]),
    paymentId: optionalId,
    reviewerId: optionalId,
    createdFrom: optionalDate,
    createdTo: optionalDate,
  })
  .refine((v) => orderedRange(v.createdFrom, v.createdTo), {
    message: 'End must follow start',
    path: ['createdTo'],
  })
export const auditFiltersSchema = z
  .object({
    reviewId: optionalId,
    paymentId: optionalId,
    actorId: optionalId,
    action: z.union([auditActionSchema, z.literal('')]),
    recordedFrom: optionalDate,
    recordedTo: optionalDate,
  })
  .refine((v) => orderedRange(v.recordedFrom, v.recordedTo), {
    message: 'End must follow start',
    path: ['recordedTo'],
  })
export type ReviewSummary = z.infer<typeof reviewSummarySchema>
export type ReviewDetails = z.infer<typeof reviewDetailsSchema>
export type AuditLog = z.infer<typeof auditSchema>
export type ReviewDecision = z.infer<typeof decisionResponseSchema>
export type DecisionAction = 'approve' | 'reject'
export type ReviewFilters = z.infer<typeof reviewFiltersSchema>
export type AuditFilters = z.infer<typeof auditFiltersSchema>
export function formatProbability(value: string | null) {
  if (value === null) return 'Not supplied (legacy evidence)'
  const [whole = '', fraction = ''] = value.split('.')
  const micros = BigInt(whole) * 1000000n + BigInt(fraction.padEnd(6, '0'))
  const part = (micros % 10000n).toString().padStart(4, '0').replace(/0+$/, '')
  return `${micros / 10000n}${part ? '.' + part : ''}%`
}
