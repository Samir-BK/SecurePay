import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { accountsApi } from '@/api/accounts'
import { useAuth } from '@/hooks/useAuth'
import { retryAccounts } from '@/utils/account-errors'
export const accountKeys = {
  all: (owner: string) => ['accounts', owner] as const,
  list: (owner: string) => ['accounts', owner, 'list'] as const,
  detail: (owner: string, id: string) => ['accounts', owner, 'detail', id] as const,
}
export function useAccounts() {
  const { user } = useAuth()
  return useQuery({
    queryKey: accountKeys.list(user?.id ?? ''),
    queryFn: ({ signal }) => accountsApi.list(signal),
    enabled: user?.role === 'CUSTOMER',
    retry: retryAccounts,
    staleTime: 0,
    refetchOnWindowFocus: true,
  })
}
export function useAccount(id: string, valid: boolean) {
  const { user } = useAuth()
  return useQuery({
    queryKey: accountKeys.detail(user?.id ?? '', id),
    queryFn: ({ signal }) => accountsApi.get(id, signal),
    enabled: valid && user?.role === 'CUSTOMER',
    retry: retryAccounts,
    staleTime: 0,
    refetchOnWindowFocus: true,
  })
}
export function useCreateAccount() {
  const { user } = useAuth()
  const cache = useQueryClient()
  const owner = user?.id ?? ''
  return useMutation({
    mutationKey: ['create-account', owner],
    mutationFn: accountsApi.create,
    retry: false,
    onSuccess: async (account) => {
      // A cleared session has no mounted list query; never repopulate its private cache.
      if (!cache.getQueryState(accountKeys.list(owner))) return
      cache.setQueryData(accountKeys.detail(owner, account.id), account)
      await cache.invalidateQueries({ queryKey: accountKeys.all(owner) })
    },
  })
}
