import axios from 'axios'
import { env } from '@/config/env'

// Infrastructure only: no requests, credentials, or authentication interceptors yet.
export const apiClient = axios.create({
  baseURL: env.VITE_API_BASE_URL,
  timeout: 10_000,
  headers: { Accept: 'application/json' },
  withCredentials: false,
})
