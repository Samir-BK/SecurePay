import axios from 'axios'
export function transferError(error: unknown) {
  const status = axios.isAxiosError(error) ? error.response?.status : undefined
  if (status === 409)
    return {
      phase: 'conflict' as const,
      message:
        'This transfer key conflicts with an existing request. Do not send a replacement. Ask your administrator to verify the payment.',
    }
  if (status === 401)
    return {
      phase: 'uncertain' as const,
      message:
        'Your session ended. Sign in as the same customer and return to Transfers to recover the original request.',
    }
  if (status === 403 || status === 404)
    return {
      phase: 'blocked' as const,
      message:
        'This request is not available or you are not eligible. The payment outcome has not been verified. Do not send a replacement.',
    }
  if (status === 400)
    return {
      phase: 'blocked' as const,
      message:
        'The backend could not validate this request. Do not submit a replacement until the original outcome has been verified.',
    }
  return {
    phase: 'uncertain' as const,
    message:
      'The outcome could not be confirmed. Money may already have moved. Check the payment or retry only the original request below.',
  }
}
export function rejectionMessage(code: string | null) {
  const messages: Record<string, string> = {
    FRAUD_REVIEW_REJECTED: 'An administrator rejected this payment after fraud review.',
    INSUFFICIENT_FUNDS: 'The source account has insufficient funds.',
    ACCOUNT_NOT_ACTIVE: 'An account is no longer active.',
    OWNER_NOT_ELIGIBLE: 'An account owner is no longer eligible.',
    BALANCE_OVERFLOW: 'The recipient account cannot accept this amount.',
  }
  return (
    (code && messages[code]) ||
    'The backend rejected this payment. No money was posted for this payment.'
  )
}
