import { parse } from 'lossless-json'
import { z } from 'zod'
import { apiClient } from '@/api/client'
import { accountIdSchema, accountSchema } from '@/schemas/account'
const textResponse = { responseType: 'text' as const, transformResponse: [(data: unknown) => data] }
function read(data: unknown): unknown {
  if (typeof data !== 'string') throw new Error('Invalid account response')
  return parse(data)
}
export const accountsApi = {
  list: async (signal?: AbortSignal) => {
    const response = await apiClient.get('/accounts', {
      ...textResponse,
      ...(signal ? { signal } : {}),
    })
    return z.array(accountSchema).parse(read(response.data))
  },
  get: async (id: string, signal?: AbortSignal) => {
    const response = await apiClient.get(`/accounts/${accountIdSchema.parse(id)}`, {
      ...textResponse,
      ...(signal ? { signal } : {}),
    })
    const account = accountSchema.parse(read(response.data))
    if (account.id.toLowerCase() !== id.toLowerCase()) throw new Error('Account identity mismatch')
    return account
  },
  create: async () => {
    const response = await apiClient.post('/accounts', undefined, textResponse)
    return accountSchema.parse(read(response.data))
  },
}
