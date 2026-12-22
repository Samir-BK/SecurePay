import { z } from 'zod'
import { isLosslessNumber } from 'lossless-json'
import { accountIdSchema } from '@/schemas/account'
import { parseBalance } from '@/utils/money'
export const paymentAmountSchema = z
  .custom<import('lossless-json').LosslessNumber>(isLosslessNumber)
  .transform((v, ctx) => {
    try {
      const minor = parseBalance(v.value)
      if (minor <= 0n) throw new Error()
      return minor
    } catch {
      ctx.addIssue({ code: 'custom', message: 'Invalid payment amount' })
      return z.NEVER
    }
  })
export const paymentLifecycleSchema = z.enum([
  'PROCESSING',
  'UNDER_REVIEW',
  'COMPLETED',
  'UNSUCCESSFUL',
])
export const paymentSchema = z
  .object({
    id: accountIdSchema,
    type: z.enum(['TRANSFER', 'SIMULATED_FUNDING']),
    sourceAccountId: accountIdSchema.nullable(),
    destinationAccountId: accountIdSchema,
    amount: paymentAmountSchema,
    currency: z.literal('EUR'),
    status: z.enum(['PENDING', 'COMPLETED', 'REJECTED']),
    lifecycleStatus: paymentLifecycleSchema.optional(),
    failureCode: z.string().nullable(),
    createdAt: z.iso.datetime({ offset: true }),
    completedAt: z.iso.datetime({ offset: true }).nullable(),
  })
  .refine(
    (p) =>
      p.status === 'PENDING'
        ? p.failureCode === null && p.completedAt === null
        : p.status === 'COMPLETED'
          ? p.failureCode === null && p.completedAt !== null
          : p.failureCode !== null && p.failureCode.trim().length > 0 && p.completedAt === null,
    'Invalid payment lifecycle response',
  )
  .refine(
    (p) =>
      p.type === 'TRANSFER'
        ? p.sourceAccountId !== null && p.sourceAccountId !== p.destinationAccountId
        : p.sourceAccountId === null,
    'Invalid payment account relationship',
  )
  .refine(
    (p) =>
      p.lifecycleStatus === undefined ||
      (p.status === 'PENDING'
        ? ['PROCESSING', 'UNDER_REVIEW'].includes(p.lifecycleStatus)
        : p.status === 'COMPLETED'
          ? p.lifecycleStatus === 'COMPLETED'
          : p.lifecycleStatus === 'UNSUCCESSFUL'),
    'Inconsistent public lifecycle status',
  )
export type Payment = z.infer<typeof paymentSchema>
export function paymentLifecycle(payment: Payment) {
  return (
    payment.lifecycleStatus ??
    (payment.status === 'COMPLETED'
      ? 'COMPLETED'
      : payment.status === 'REJECTED'
        ? 'UNSUCCESSFUL'
        : 'PROCESSING')
  )
}
