import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { paymentsApi } from '@/api/payments'
import { transactionsApi } from '@/api/transactions'
import { historyKeys } from '@/config/history-keys'
import { useAuth } from '@/hooks/useAuth'
import { useBoundedPaymentRefresh } from '@/hooks/useBoundedPaymentRefresh'
import { usePaymentCompletion } from '@/hooks/usePaymentCompletion'
import { retryAccounts } from '@/utils/account-errors'
export function useHistoryPagination() {
  const [page, setPage] = useState(0)
  const [size, setRows] = useState(20)
  return {
    page,
    size,
    setPage,
    setSize: (next: number) => {
      setPage(0)
      setRows(next)
    },
  }
}
export function usePaymentHistory(page: number, size: number) {
  const { user } = useAuth()
  const query = useQuery({
    queryKey: historyKeys.paymentPage(user?.id ?? '', page, size),
    queryFn: ({ signal }) => paymentsApi.list(page, size, signal),
    enabled: user?.role === 'CUSTOMER',
    retry: false,
    staleTime: 0,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  })
  usePaymentCompletion(query.data?.content)
  const refresh = useBoundedPaymentRefresh(
    `history:${page}:${size}`,
    !!query.data?.content.some((p) => p.status === 'PENDING'),
    query.isFetching,
    query.isError,
    query.refetch,
  )
  return { ...query, refreshPaused: refresh.paused }
}
export function usePayment(id: string, valid: boolean) {
  const { user } = useAuth()
  const query = useQuery({
    queryKey: historyKeys.payment(user?.id ?? '', id),
    queryFn: ({ signal }) => paymentsApi.get(id, signal),
    enabled: valid && user?.role === 'CUSTOMER',
    retry: false,
    staleTime: 0,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  })
  usePaymentCompletion(query.data ? [query.data] : undefined)
  const refresh = useBoundedPaymentRefresh(
    `payment:${id}`,
    query.data?.status === 'PENDING',
    query.isFetching,
    query.isError,
    query.refetch,
  )
  return { ...query, refreshPaused: refresh.paused }
}
export function useTransactions(id: string, page: number, size: number) {
  const { user } = useAuth()
  return useQuery({
    queryKey: historyKeys.transactionPage(user?.id ?? '', id, page, size),
    queryFn: ({ signal }) => transactionsApi.list(id, page, size, signal),
    enabled: user?.role === 'CUSTOMER',
    retry: retryAccounts,
    staleTime: 0,
    refetchOnWindowFocus: true,
  })
}
