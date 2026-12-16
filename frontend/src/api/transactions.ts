import { parse } from 'lossless-json'
import { apiClient } from '@/api/client'
import { accountIdSchema } from '@/schemas/account'
import { paginationSchema, readPage } from '@/schemas/page'
import { transactionSchema } from '@/schemas/transaction'
export const transactionsApi = {
  list: async (id: string, page: number, size: number, signal?: AbortSignal) => {
    accountIdSchema.parse(id)
    paginationSchema.parse({ page, size })
    const response = await apiClient.get(`/accounts/${id}/transactions`, {
      responseType: 'text',
      transformResponse: [(data: unknown) => data],
      params: { page, size },
      ...(signal ? { signal } : {}),
    })
    if (typeof response.data !== 'string') throw new Error('Invalid transaction history response')
    const result = readPage(transactionSchema, parse(response.data), page, size)
    if (result.content.some((row) => row.accountId.toLowerCase() !== id.toLowerCase()))
      throw new Error('Transaction account mismatch')
    return result
  },
}
