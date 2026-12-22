import { useQuery } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import { fraudReviewsApi } from '@/api/fraud-reviews'
import { reviewKeys } from '@/config/review-keys'
import type { ReviewFilters, AuditFilters } from '@/schemas/fraud-review'
export function useFraudReviews(filters: ReviewFilters, page: number, size: number) {
  const { user } = useAuth()
  return useQuery({
    queryKey: reviewKeys.list(user?.id ?? '', filters, page, size),
    queryFn: ({ signal }) => fraudReviewsApi.list(filters, page, size, signal),
    enabled: user?.role === 'ADMIN',
    retry: false,
    gcTime: 0,
    staleTime: 0,
  })
}
export function useFraudReview(id: string, valid: boolean) {
  const { user } = useAuth()
  return useQuery({
    queryKey: reviewKeys.detail(user?.id ?? '', id),
    queryFn: ({ signal }) => fraudReviewsApi.get(id, signal),
    enabled: valid && user?.role === 'ADMIN',
    retry: false,
    gcTime: 0,
    staleTime: 0,
    refetchOnWindowFocus: true,
    refetchInterval: (query) =>
      query.state.data?.payment.status === 'PENDING' &&
      ['READY', 'RUNNING'].includes(query.state.data.execution?.stage ?? '')
        ? 5000
        : false,
  })
}
export function useAuditLogs(filters: AuditFilters, page: number, size: number, valid = true) {
  const { user } = useAuth()
  return useQuery({
    queryKey: reviewKeys.audits(user?.id ?? '', filters, page, size),
    queryFn: ({ signal }) => fraudReviewsApi.audits(filters, page, size, signal),
    enabled: valid && user?.role === 'ADMIN',
    retry: false,
    gcTime: 0,
    staleTime: 0,
  })
}
