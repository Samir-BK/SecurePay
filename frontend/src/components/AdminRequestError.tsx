import axios from 'axios'
import { ErrorState } from '@/components/ErrorState'
export function AdminRequestError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const status = axios.isAxiosError(error) ? error.response?.status : undefined
  const denied = status === 401 || status === 403 || status === 404
  return (
    <ErrorState
      title={
        status === 401
          ? 'Session expired'
          : status === 403
            ? 'Administrator access required'
            : status === 404
              ? 'Payment unavailable'
              : 'Administrator request unavailable'
      }
      description={
        status === 401
          ? 'Please sign in again.'
          : status === 403
            ? 'Your user is not eligible for this administrator operation.'
            : status === 404
              ? 'This payment could not be found or is not available to you.'
              : 'The request could not be completed. Please try again.'
      }
      {...(!denied ? { onRetry } : {})}
    />
  )
}
