import { z } from 'zod'
import { transferSchema } from '@/schemas/transfer'
export const fundingSchema = z.object({
  destinationAccountId: z
    .string()
    .trim()
    .uuid('Enter a valid customer account ID')
    .transform((v) => v.toLowerCase()),
  amount: transferSchema.shape.amount,
})
export type FundingDetails = z.infer<typeof fundingSchema>
export interface FundingPayload {
  readonly destinationAccountId: string
  readonly amount: string
}
