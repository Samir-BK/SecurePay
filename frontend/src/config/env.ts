import { publicEnvSchema } from '@/schemas/env.schema'

export const env = publicEnvSchema.parse({ VITE_API_BASE_URL: import.meta.env.VITE_API_BASE_URL })
