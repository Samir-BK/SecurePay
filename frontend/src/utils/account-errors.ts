import axios from 'axios'
export function accountError(error: unknown) {
  const status = axios.isAxiosError(error) ? error.response?.status : undefined
  if (status === 404)
    return {
      title: 'Account unavailable',
      description: 'This account could not be found or is not available to you.',
      retry: false,
    }
  if (status === 403)
    return {
      title: 'Access unavailable',
      description: 'Your user is not eligible to access these accounts.',
      retry: false,
    }
  if (status === 401)
    return { title: 'Session expired', description: 'Please sign in again.', retry: false }
  return {
    title: 'Unable to load accounts',
    description: 'Account information is unavailable. Please try again.',
    retry: true,
  }
}
export function retryAccounts(failures: number, error: unknown) {
  return (
    failures < 1 && axios.isAxiosError(error) && (!error.response || error.response.status >= 500)
  )
}
