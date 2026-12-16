import axios from 'axios'
import { transferError } from '@/utils/transfer-errors'
export function fundingError(error: unknown) {
  const status = axios.isAxiosError(error) ? error.response?.status : undefined
  if (status === 409)
    return {
      phase: 'conflict' as const,
      message:
        'This funding key conflicts with an existing request. Do not issue replacement funding; verify the original payment.',
    }
  if (status === 401)
    return {
      phase: 'uncertain' as const,
      message:
        'Your session ended. Sign in as the same administrator and return to Funding to recover the original request.',
    }
  if (status === undefined || status >= 500)
    return {
      phase: 'uncertain' as const,
      message:
        'The simulated funding outcome could not be confirmed. The customer may already have been credited. Check the original payment or retry only the original funding request.',
    }
  return transferError(error)
}
