import { parse } from 'lossless-json'
import { apiClient } from '@/api/client'
import { paymentTextResponse } from '@/api/payment-transport'
import { accountIdSchema } from '@/schemas/identifiers'
import { paginationSchema, readPage } from '@/schemas/page'
import {
  reviewSummarySchema,
  reviewDetailsSchema,
  decisionResponseSchema,
  auditSchema,
  reviewFiltersSchema,
  auditFiltersSchema,
  reviewDecisionSchema,
} from '@/schemas/fraud-review'
import type { ReviewFilters, AuditFilters, DecisionAction } from '@/schemas/fraud-review'
const read = (data: unknown) => {
  if (typeof data !== 'string') throw new Error('Invalid review response')
  return parse(data)
}
const params = (filters: object, page: number, size: number) => ({
  ...Object.fromEntries(Object.entries(filters).filter(([, v]) => v !== '')),
  ...paginationSchema.parse({ page, size }),
})
export const fraudReviewsApi = {
  list: async (filters: ReviewFilters, page: number, size: number, signal?: AbortSignal) => {
    const response = await apiClient.get('/admin/fraud-reviews', {
      ...paymentTextResponse,
      params: params(reviewFiltersSchema.parse(filters), page, size),
      ...(signal ? { signal } : {}),
    })
    return readPage(reviewSummarySchema, read(response.data), page, size)
  },
  get: async (id: string, signal?: AbortSignal) => {
    const response = await apiClient.get(`/admin/fraud-reviews/${accountIdSchema.parse(id)}`, {
      ...paymentTextResponse,
      ...(signal ? { signal } : {}),
    })
    const result = reviewDetailsSchema.parse(read(response.data))
    if (result.review.id !== id.toLowerCase()) throw new Error('Review identity mismatch')
    return result
  },
  audits: async (filters: AuditFilters, page: number, size: number, signal?: AbortSignal) => {
    const response = await apiClient.get('/admin/audit-logs', {
      ...paymentTextResponse,
      params: params(auditFiltersSchema.parse(filters), page, size),
      ...(signal ? { signal } : {}),
    })
    return readPage(auditSchema, read(response.data), page, size)
  },
  decide: async (id: string, paymentId: string, action: DecisionAction, justification: string) => {
    if (action !== 'approve' && action !== 'reject') throw new Error('Invalid action')
    const body = reviewDecisionSchema.parse({ justification })
    const response = await apiClient.post(
      `/admin/fraud-reviews/${accountIdSchema.parse(id)}/${action}`,
      body,
      paymentTextResponse,
    )
    const result = decisionResponseSchema.parse(read(response.data))
    const replay: unknown = response.headers['idempotent-replay']
    if (
      response.status !== 200 ||
      result.reviewId !== id.toLowerCase() ||
      result.paymentId !== paymentId.toLowerCase() ||
      result.status !== (action === 'approve' ? 'APPROVED' : 'REJECTED') ||
      (replay !== undefined && replay !== String(result.replayed))
    )
      throw new Error('Decision response mismatch')
    return result
  },
}
