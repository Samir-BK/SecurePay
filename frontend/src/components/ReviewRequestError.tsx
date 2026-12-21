import axios from 'axios'
import { ErrorState } from '@/components/ErrorState'
export function ReviewRequestError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const status = axios.isAxiosError(error) ? error.response?.status : undefined
  return (
    <ErrorState
      title={
        status === 404
          ? 'Review unavailable'
          : status === 403
            ? 'Administrator access required'
            : status === 401
              ? 'Session expired'
              : 'Review data unavailable'
      }
      description={
        status === 404
          ? 'The review was not found or is unavailable to you.'
          : status === 401
            ? 'Sign in again to continue.'
            : 'The request could not be completed. Check your access and try again.'
      }
      {...(![401, 403, 404].includes(status ?? 0) ? { onRetry } : {})}
    />
  )
}
