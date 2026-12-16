import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { parse } from 'lossless-json'
import { AxiosError } from 'axios'
import { apiClient } from '@/api/client'
import { bindSession } from '@/api/session'
import { paymentsApi, matchPayment } from '@/api/payments'
import { transactionsApi } from '@/api/transactions'
import { paymentSchema } from '@/schemas/payment'
import { paginationSchema, readPage } from '@/schemas/page'
import { account } from '@/test/accounts'
import { payment, paymentJson, payload } from '@/test/payments'
import { pageJson, transactionJson } from '@/test/history'
const original = apiClient.defaults.adapter
let cleanup = () => {}
beforeEach(() => {
  cleanup = bindSession(() => 'session', vi.fn())
})
afterEach(() => {
  cleanup()
  if (original) apiClient.defaults.adapter = original
  else delete apiClient.defaults.adapter
})
function respond(data: string) {
  apiClient.defaults.adapter = (config) =>
    Promise.resolve({ data, status: 200, statusText: '', headers: {}, config })
}
describe('history API contracts', () => {
  it('requests only backend page/size parameters and preserves exact monetary values', async () => {
    const signal = new AbortController().signal
    apiClient.defaults.adapter = (config) => {
      expect(config.url).toBe('/payments')
      expect(config.params).toEqual({ page: 1, size: 10 })
      expect(config.signal).toBe(signal)
      expect(config.headers.get('Authorization')).toBe('Bearer session')
      return Promise.resolve({
        data: pageJson([paymentJson('99999999999999999.99')], 1, 10, 11),
        status: 200,
        statusText: '',
        headers: {},
        config,
      })
    }
    const page = await paymentsApi.list(1, 10, signal)
    expect(page.content[0]?.amount).toBe(9999999999999999999n)
    expect(page.totalElements).toBe(11n)
  })
  it('supports simulated funding and all payment lifecycle statuses', async () => {
    respond(
      pageJson([
        paymentJson('100.00', { type: 'SIMULATED_FUNDING', sourceAccountId: null }),
        paymentJson('12.34', { status: 'PENDING', completedAt: null }),
        paymentJson('12.34', {
          status: 'REJECTED',
          failureCode: 'INSUFFICIENT_FUNDS',
          completedAt: null,
        }),
      ]),
    )
    const page = await paymentsApi.list(0, 20)
    expect(page.content.map((row) => row.status)).toEqual(['COMPLETED', 'PENDING', 'REJECTED'])
    expect(page.content[0]?.sourceAccountId).toBeNull()
    expect(() => matchPayment(page.content[0]!, payload)).toThrow('does not match')
  })
  it('validates funding/transfer account relationships', () => {
    expect(
      paymentSchema.safeParse(parse(paymentJson('12.34', { sourceAccountId: null }))).success,
    ).toBe(false)
    expect(
      paymentSchema.safeParse(parse(paymentJson('12.34', { type: 'SIMULATED_FUNDING' }))).success,
    ).toBe(false)
  })
  it('requests owned-account transaction pages and retains direction and cents', async () => {
    apiClient.defaults.adapter = (config) => {
      expect(config.url).toBe(`/accounts/${account.id}/transactions`)
      expect(config.params).toEqual({ page: 0, size: 20 })
      return Promise.resolve({
        data: pageJson([transactionJson('99999999999999999.99')]),
        status: 200,
        statusText: '',
        headers: {},
        config,
      })
    }
    const page = await transactionsApi.list(account.id, 0, 20)
    expect(page.content[0]?.amount).toBe(9999999999999999999n)
    expect(page.content[0]?.side).toBe('DEBIT')
  })
  it('rejects transactions for a different account and invalid precision', async () => {
    respond(pageJson([transactionJson()]))
    await expect(transactionsApi.list(payload.destinationAccountId, 0, 20)).rejects.toThrow(
      'account mismatch',
    )
    respond(pageJson([transactionJson('1.001')]))
    await expect(transactionsApi.list(account.id, 0, 20)).rejects.toThrow()
  })
  it.each([
    [-1, 20],
    [0, 0],
    [0, 101],
    [2147483647, 100],
    [1.5, 20],
  ])('rejects unsupported pagination %s/%s', (page, size) => {
    expect(paginationSchema.safeParse({ page, size }).success).toBe(false)
  })
  it('checks page metadata without rounding counts', () => {
    const page = readPage(
      paymentSchema,
      parse(
        '{"content":[],"page":0,"size":20,"totalElements":9007199254740993,"totalPages":2147483647}',
      ),
      0,
      20,
    )
    expect(page.totalElements).toBe(9007199254740993n)
    expect(() => readPage(paymentSchema, parse(pageJson([], 1)), 0, 20)).toThrow('Unexpected page')
    expect(() =>
      readPage(
        paymentSchema,
        parse('{"content":[],"page":0,"size":20,"totalElements":21,"totalPages":1}'),
        0,
        20,
      ),
    ).toThrow()
  })
  it('preserves ownership errors without exposing response content', async () => {
    apiClient.defaults.adapter = (config) =>
      Promise.reject(
        new AxiosError('Denied', '', config, null, {
          data: 'PRIVATE',
          status: 404,
          statusText: '',
          headers: {},
          config,
        }),
      )
    await expect(paymentsApi.get(payment.id)).rejects.toMatchObject({ response: { status: 404 } })
    await expect(transactionsApi.list(account.id, 0, 20)).rejects.toMatchObject({
      response: { status: 404 },
    })
  })
})
