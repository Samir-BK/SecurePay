// Node-only integration transport: reproduce browser cookie handling without adding a runtime dependency.
import { vi } from 'vitest'
vi.mock('axios', async (original) => {
  const actual = await original<typeof import('axios')>()
  const create = actual.default.create.bind(actual.default)
  return {
    ...actual,
    default: {
      ...actual.default,
      create: (...args: Parameters<typeof create>) => {
        const client = create(...args)
        if (client.defaults.withCredentials) {
          const cookies = new Map<string, string>()
          client.interceptors.request.use((config) => {
            if (config.withCredentials && cookies.size)
              config.headers.set(
                'Cookie',
                [...cookies].map(([key, value]) => `${key}=${value}`).join('; '),
              )
            return config
          })
          client.interceptors.response.use((response) => {
            for (const raw of response.headers['set-cookie'] ?? []) {
              const first = raw.split(';')[0] ?? ''
              const index = first.indexOf('=')
              if (index > 0) cookies.set(first.slice(0, index), first.slice(index + 1))
            }
            return response
          })
        }
        return client
      },
    },
  }
})
