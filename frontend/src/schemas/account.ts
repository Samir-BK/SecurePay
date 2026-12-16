import { z } from 'zod'
import { isLosslessNumber } from 'lossless-json'
import { parseBalance } from '@/utils/money'
import { accountIdSchema } from '@/schemas/identifiers'
export { accountIdSchema } from '@/schemas/identifiers'
const balanceSchema = z
  .custom<import('lossless-json').LosslessNumber>(isLosslessNumber)
  .transform((value, ctx) => {
    try {
      return parseBalance(value.value)
    } catch {
      ctx.addIssue({ code: 'custom', message: 'Invalid account balance' })
      return z.NEVER
    }
  })
export const accountSchema = z.object({
  id: accountIdSchema,
  accountNumber: z.string().regex(/^\d{20}$/),
  currency: z.literal('EUR'),
  balance: balanceSchema,
  status: z.enum(['ACTIVE', 'FROZEN', 'CLOSED']),
  createdAt: z.iso.datetime({ offset: true }),
  updatedAt: z.iso.datetime({ offset: true }),
})
export type Account = z.infer<typeof accountSchema>
