import axios from 'axios'
import { env } from '@/config/env'

// AuthProvider installs and removes session-scoped interceptors.
export const apiClient = axios.create({
  baseURL: env.VITE_API_BASE_URL,
  timeout: 10_000,
  headers: { Accept: 'application/json' },
  withCredentials: false,
})
