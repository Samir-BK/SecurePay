import { z } from 'zod'
import { accountIdSchema } from '@/schemas/account'
import { parseBalance } from '@/utils/money'
export const transferSchema = z
  .object({
    sourceAccountId: accountIdSchema.transform((v) => v.toLowerCase()),
    destinationAccountId: z
      .string()
      .trim()
      .uuid('Enter a valid recipient account ID')
      .transform((v) => v.toLowerCase()),
    amount: z.string().refine((value) => {
      try {
        return parseBalance(value) > 0n
      } catch {
        return false
      }
    }, 'Enter a positive EUR amount with at most 17 integer digits and 2 decimal places'),
  })
  .refine((v) => v.sourceAccountId !== v.destinationAccountId, {
    path: ['destinationAccountId'],
    message: 'Choose a different destination account',
  })
export type TransferDetails = z.infer<typeof transferSchema>
export interface TransferPayload {
  readonly sourceAccountId: string
  readonly destinationAccountId: string
  readonly amount: string
}
