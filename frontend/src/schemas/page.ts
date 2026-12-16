import { z } from 'zod'
import { isLosslessNumber } from 'lossless-json'
const integer = z
  .custom<import('lossless-json').LosslessNumber>(isLosslessNumber)
  .transform((v, ctx) => {
    if (!/^(0|[1-9]\d*)$/.test(v.value)) {
      ctx.addIssue({ code: 'custom', message: 'Invalid page metadata' })
      return z.NEVER
    }
    return BigInt(v.value)
  })
const bounded = integer.refine((v) => v <= 2147483647n).transform((v) => Number(v))
export const paginationSchema = z
  .object({ page: z.number().int().min(0).max(2147483647), size: z.number().int().min(1).max(100) })
  .refine((v) => v.page * v.size <= 2147483647, 'Pagination offset exceeds backend limit')
export function pageSchema<T>(item: z.ZodType<T>) {
  return z
    .object({
      content: z.array(item),
      page: bounded,
      size: bounded.refine((v) => v >= 1 && v <= 100),
      totalElements: integer,
      totalPages: bounded,
    })
    .refine((v) => {
      const pages = (v.totalElements + BigInt(v.size) - 1n) / BigInt(v.size)
      return (
        (v.content.length === 0 || v.page < v.totalPages) &&
        v.content.length <= v.size &&
        BigInt(v.content.length) <= v.totalElements &&
        v.totalPages === Number(pages > 2147483647n ? 2147483647n : pages)
      )
    }, 'Inconsistent page metadata')
}
export function readPage<T>(item: z.ZodType<T>, raw: unknown, page: number, size: number) {
  const result = pageSchema(item).parse(raw)
  if (result.page !== page || result.size !== size) throw new Error('Unexpected page response')
  return result
}
export interface HistoryPage<T> {
  content: T[]
  page: number
  size: number
  totalElements: bigint
  totalPages: number
}
