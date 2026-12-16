import { ErrorState } from '@/components/ErrorState'
import { accountError } from '@/utils/account-errors'
export function AccountError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const info = accountError(error)
  return (
    <ErrorState
      title={info.title}
      description={info.description}
      {...(info.retry ? { onRetry } : {})}
    />
  )
}
