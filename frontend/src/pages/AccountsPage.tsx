import { AccountCards } from '@/components/AccountCards'
import { AccountError } from '@/components/AccountError'
import { CreateAccountDialog } from '@/components/CreateAccountDialog'
import { EmptyState } from '@/components/EmptyState'
import { LoadingState } from '@/components/LoadingState'
import { PageHeader } from '@/components/PageHeader'
import { useAccounts } from '@/hooks/useAccounts'
import { usePageTitle } from '@/hooks/usePageTitle'
export function AccountsPage() {
  usePageTitle('Accounts')
  const query = useAccounts()
  return (
    <>
      <PageHeader
        title="Accounts"
        description="Your accounts, together in one place."
        action={<CreateAccountDialog />}
      />
      {query.isPending ? (
        <LoadingState label="Loading accounts…" />
      ) : query.isError ? (
        <AccountError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : query.data.length === 0 ? (
        <EmptyState
          title="No accounts yet"
          description="Create your first EUR account to get started."
        />
      ) : (
        <AccountCards accounts={query.data} />
      )}
    </>
  )
}
