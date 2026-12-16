import axios from 'axios'
export function authError(error: unknown) {
  if (axios.isAxiosError(error)) {
    if (!error.response) return 'Unable to connect. Check your connection and try again.'
    if (error.response.status === 401) return 'Email or password is incorrect.'
    if (error.response.status === 409) return 'Registration could not be completed with this email.'
    if (error.response.status === 400) return 'Check your details and try again.'
    if (error.response.status === 429) return 'Too many attempts. Please try again later.'
  }
  return 'Unable to complete your request. Please try again.'
}

export function validationFields(error: unknown): string[] {
  if (!axios.isAxiosError(error) || error.response?.status !== 400) return []
  const data: unknown = error.response.data
  if (typeof data !== 'object' || data === null || !('validationErrors' in data)) return []
  const fields = data.validationErrors
  return typeof fields === 'object' && fields !== null ? Object.keys(fields) : []
}
