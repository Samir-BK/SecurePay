import { useQuery } from '@tanstack/react-query'
import { adminApi } from '@/api/admin'
import { adminKeys } from '@/config/admin-keys'
import { useAuth } from '@/hooks/useAuth'
import { retryAccounts } from '@/utils/account-errors'
export function useAdminStatus() {
  const { user } = useAuth()
  return useQuery({
    queryKey: adminKeys.status(user?.id ?? ''),
    queryFn: ({ signal }) => adminApi.status(signal),
    enabled: user?.role === 'ADMIN',
    retry: retryAccounts,
    staleTime: 0,
    refetchOnWindowFocus: true,
  })
}
export function useAdminPayment(id: string, valid: boolean) {
  const { user } = useAuth()
  return useQuery({
    queryKey: adminKeys.payment(user?.id ?? '', id),
    queryFn: ({ signal }) => adminApi.get(id, signal),
    enabled: valid && user?.role === 'ADMIN',
    retry: retryAccounts,
    staleTime: 0,
    refetchOnWindowFocus: true,
  })
}
