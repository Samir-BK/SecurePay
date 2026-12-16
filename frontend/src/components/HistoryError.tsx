import axios from 'axios'
import { ErrorState } from '@/components/ErrorState'
export function HistoryError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const status = axios.isAxiosError(error) ? error.response?.status : undefined
  const denied = status === 401 || status === 403 || status === 404
  return (
    <ErrorState
      title={
        status === 404
          ? 'History unavailable'
          : status === 401
            ? 'Session expired'
            : status === 403
              ? 'Access unavailable'
              : 'Unable to load history'
      }
      description={
        status === 404
          ? 'This resource could not be found or is not available to you.'
          : status === 401
            ? 'Please sign in again.'
            : status === 403
              ? 'Your user is not eligible to view this history.'
              : 'History could not be loaded. Please try again.'
      }
      {...(!denied ? { onRetry } : {})}
    />
  )
}
