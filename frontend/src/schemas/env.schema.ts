import { z } from 'zod'

const httpUrl = z.url().refine(
  (value) => {
    if (!URL.canParse(value)) return false
    const url = new URL(value)
    return (
      (url.protocol === 'http:' || url.protocol === 'https:') &&
      !url.username &&
      !url.password &&
      !url.search &&
      !url.hash
    )
  },
  { message: 'Use an HTTP(S) URL without credentials, query parameters, or a fragment' },
)

const relativeApiPath = z.string().regex(/^\/(?!\/)[a-zA-Z0-9/_-]*$/, {
  message: 'Use a root-relative API path such as /api',
})

export const publicEnvSchema = z.object({
  VITE_API_BASE_URL: z
    .union([httpUrl, relativeApiPath])
    .default('/api')
    .transform((value) => (value === '/' ? '/' : value.replace(/\/+$/, ''))),
})

export const proxyEnvSchema = z.object({
  BACKEND_PROXY_TARGET: httpUrl.default('http://127.0.0.1:8080'),
})
