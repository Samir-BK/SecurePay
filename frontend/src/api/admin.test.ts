import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AxiosError } from 'axios'
import { apiClient } from '@/api/client'
import { bindSession } from '@/api/session'
import { adminApi, fundingLocation, matchFunding } from '@/api/admin'
import { fundingSchema } from '@/schemas/funding'
import { fundingJson, fundingPayment, fundingPayload } from '@/test/funding'
import { payment, paymentJson } from '@/test/payments'
const original = apiClient.defaults.adapter
let cleanup = () => {}
const key = '550e8400-e29b-41d4-a716-446655440009'
beforeEach(() => {
  cleanup = bindSession(() => 'admin-token', vi.fn())
})
afterEach(() => {
  cleanup()
  if (original) apiClient.defaults.adapter = original
  else delete apiClient.defaults.adapter
})
describe('administrator contracts and exact funding', () => {
  it.each(['0.01', '12.34', '99999999999999999.99'])('validates exact amount %s', (amount) => {
    expect(fundingSchema.safeParse({ ...fundingPayload, amount }).success).toBe(true)
  })
  it.each(['0', '-1', '1.001', '1e2', '1,00', ' 1.00 ', 'NaN', '100000000000000000.00'])(
    'rejects invalid amount %s',
    (amount) => {
      expect(fundingSchema.safeParse({ ...fundingPayload, amount }).success).toBe(false)
    },
  )
  it('requires a customer account UUID and normalizes case', () => {
    expect(
      fundingSchema.safeParse({ ...fundingPayload, destinationAccountId: '00012345678901234567' })
        .success,
    ).toBe(false)
    expect(
      fundingSchema.parse({
        ...fundingPayload,
        destinationAccountId: ` ${fundingPayload.destinationAccountId.toUpperCase()} `,
      }).destinationAccountId,
    ).toBe(fundingPayload.destinationAccountId)
  })
  it('checks authenticated administrator status without inventing metrics', async () => {
    apiClient.defaults.adapter = (config) => {
      expect(config.url).toBe('/admin/status')
      expect(config.headers.get('Authorization')).toBe('Bearer admin-token')
      return Promise.resolve({
        data: JSON.stringify({ status: 'UP', message: 'Administrator access granted' }),
        status: 200,
        statusText: '',
        headers: {},
        config,
      })
    }
    expect(await adminApi.status()).toEqual({
      status: 'UP',
      message: 'Administrator access granted',
    })
  })
  it('sends exact numeric money with no actor fields and recognizes replay', async () => {
    const requests: unknown[] = []
    apiClient.defaults.adapter = (config) => {
      requests.push([config.data, config.headers.get('Idempotency-Key')])
      expect(config.url).toBe('/admin/payments/funding')
      expect(config.data).toBe(
        `{"destinationAccountId":"${fundingPayload.destinationAccountId}","amount":99999999999999999.99}`,
      )
      return Promise.resolve({
        data: fundingJson('99999999999999999.99'),
        status: 200,
        statusText: '',
        headers: { 'idempotent-replay': 'true' },
        config,
      })
    }
    const input = { ...fundingPayload, amount: '99999999999999999.99' }
    expect((await adminApi.fund(input, key)).payment.amount).toBe(9999999999999999999n)
    expect((await adminApi.fund(input, key)).replayed).toBe(true)
    expect(requests[0]).toEqual(requests[1])
  })
  it('uses the administrator detail endpoint for either payment type', async () => {
    apiClient.defaults.adapter = (config) => {
      expect(config.url).toBe(`/admin/payments/${payment.id}`)
      return Promise.resolve({
        data: paymentJson(),
        status: 200,
        statusText: '',
        headers: {},
        config,
      })
    }
    expect((await adminApi.get(payment.id)).type).toBe('TRANSFER')
    await expect(adminApi.get('../users/me')).rejects.toThrow()
  })
  it('rejects funding responses that do not match type, amount or destination', () => {
    for (const result of [
      payment,
      { ...fundingPayment, amount: 1n },
      { ...fundingPayment, destinationAccountId: payment.id },
    ])
      expect(() => matchFunding(result, fundingPayload)).toThrow('does not match')
  })
  it('uses administrator-only recovery Locations without following arbitrary URLs', () => {
    const error = (location: string) =>
      new AxiosError('unavailable', '', undefined, undefined, {
        data: '',
        status: 503,
        statusText: '',
        headers: { location },
        config: {} as never,
      })
    expect(fundingLocation(error(`http://backend.test/api/admin/payments/${payment.id}`))).toBe(
      payment.id,
    )
    for (const location of [
      `/api/payments/${payment.id}`,
      '/api/admin/payments/not-an-id',
      'https://outside.test/steal',
      `/api/admin/payments/${payment.id}?x=1`,
    ])
      expect(fundingLocation(error(location))).toBeUndefined()
  })
  it('rejects unexpected replay metadata and malformed lifecycle data', async () => {
    apiClient.defaults.adapter = (config) =>
      Promise.resolve({ data: fundingJson(), status: 201, statusText: '', headers: {}, config })
    await expect(adminApi.fund(fundingPayload, key)).rejects.toThrow('replay metadata')
  })
})
