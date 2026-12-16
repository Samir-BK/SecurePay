import { z } from 'zod'
import { accountIdSchema } from '@/schemas/account'
import { paymentAmountSchema } from '@/schemas/payment'
export const transactionSchema = z.object({
  id: accountIdSchema,
  paymentId: accountIdSchema,
  accountId: accountIdSchema,
  type: z.enum(['TRANSFER', 'SIMULATED_FUNDING']),
  side: z.enum(['DEBIT', 'CREDIT']),
  amount: paymentAmountSchema,
  currency: z.literal('EUR'),
  createdAt: z.iso.datetime({ offset: true }),
})
export type Transaction = z.infer<typeof transactionSchema>
