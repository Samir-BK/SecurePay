import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AxiosError } from 'axios'
import type { AxiosAdapter } from 'axios'
import { accountsApi } from '@/api/accounts'
import { apiClient } from '@/api/client'
import { bindSession } from '@/api/session'
import { account, accountJson } from '@/test/accounts'
let cleanup = () => {}
const original = apiClient.defaults.adapter
beforeEach(() => {
  cleanup = bindSession(() => 'test-session', vi.fn())
})
afterEach(() => {
  cleanup()
  if (original) apiClient.defaults.adapter = original
  else delete apiClient.defaults.adapter
})
function respond(data: string) {
  const adapter: AxiosAdapter = (config) =>
    Promise.resolve({ data, status: 200, statusText: '', headers: {}, config })
  apiClient.defaults.adapter = adapter
}
describe('account API contracts', () => {
  it('preserves maximum balance precision and leading zeros from raw JSON', async () => {
    respond(`[${accountJson('99999999999999999.99')}]`)
    const result = await accountsApi.list()
    expect(result[0]?.balance).toBe(9999999999999999999n)
    expect(result[0]?.accountNumber).toBe(account.accountNumber)
  })
  it('creates without request body or owner fields and attaches bearer', async () => {
    apiClient.defaults.adapter = (config) => {
      expect(config.method).toBe('post')
      expect(config.url).toBe('/accounts')
      expect(config.data).toBeUndefined()
      expect(config.headers.get('Authorization')).toBe('Bearer test-session')
      return Promise.resolve({
        data: accountJson('0.00'),
        status: 201,
        statusText: '',
        headers: {},
        config,
      })
    }
    expect((await accountsApi.create()).balance).toBe(0n)
  })
  it('retrieves only a valid UUID and passes cancellation signals', async () => {
    const controller = new AbortController()
    apiClient.defaults.adapter = (config) => {
      expect(config.url).toBe(`/accounts/${account.id}`)
      expect(config.signal).toBe(controller.signal)
      return Promise.resolve({
        data: accountJson(),
        status: 200,
        statusText: '',
        headers: {},
        config,
      })
    }
    expect((await accountsApi.get(account.id, controller.signal)).id).toBe(account.id)
    await expect(accountsApi.get('../users/me')).rejects.toThrow()
  })
  it.each(['1.001', '-0.01', '100000000000000000.00'])(
    'rejects invalid balances %s',
    async (amount) => {
      respond(accountJson(amount))
      await expect(accountsApi.list()).rejects.toThrow()
      respond(accountJson(amount))
      await expect(accountsApi.get(account.id)).rejects.toThrow()
    },
  )
  it('rejects wrong currency, numeric account numbers and malformed responses', async () => {
    for (const raw of [
      accountJson().replace('EUR', 'USD'),
      accountJson().replace(`"${account.accountNumber}"`, '123'),
      '{bad json}',
      accountJson().replace('ACTIVE', 'UNKNOWN'),
    ]) {
      respond(raw)
      await expect(accountsApi.create()).rejects.toThrow()
    }
  })
  it('rejects mismatched detail identity', async () => {
    respond(accountJson())
    await expect(accountsApi.get('550e8400-e29b-41d4-a716-446655440002')).rejects.toThrow(
      'Account identity mismatch',
    )
  })
  it('preserves ownership 404 and authorization 403 responses', async () => {
    for (const status of [404, 403]) {
      apiClient.defaults.adapter = (config) =>
        Promise.reject(
          new AxiosError('Denied', '', config, null, {
            data: '{}',
            status,
            statusText: '',
            headers: {},
            config,
          }),
        )
      await expect(accountsApi.get(account.id)).rejects.toMatchObject({ response: { status } })
    }
  })
})
