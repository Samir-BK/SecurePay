import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AxiosError, AxiosHeaders } from 'axios'
import { apiClient } from '@/api/client'
import { bindSession } from '@/api/session'
import { paymentsApi, paymentLocation } from '@/api/payments'
import { payment, paymentJson, payload } from '@/test/payments'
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
const key = '550e8400-e29b-41d4-a716-446655440009'
describe('payment transport', () => {
  it('sends exact numeric JSON and the original idempotency key', async () => {
    apiClient.defaults.adapter = (config) => {
      expect(config.url).toBe('/payments/transfers')
      expect(config.data).toBe(
        `{"sourceAccountId":"${payload.sourceAccountId}","destinationAccountId":"${payload.destinationAccountId}","amount":99999999999999999.99}`,
      )
      expect(config.headers.get('Idempotency-Key')).toBe(key)
      expect(config.headers.get('Authorization')).toBe('Bearer session')
      return Promise.resolve({
        data: paymentJson('99999999999999999.99'),
        status: 201,
        statusText: '',
        headers: { 'idempotent-replay': 'false' },
        config,
      })
    }
    const result = await paymentsApi.transfer({ ...payload, amount: '99999999999999999.99' }, key)
    expect(result.payment.amount).toBe(9999999999999999999n)
    expect(result.replayed).toBe(false)
  })
  it('recognizes replay and preserves the same payload and key across calls', async () => {
    const requests: unknown[] = []
    apiClient.defaults.adapter = (config) => {
      requests.push([config.data, config.headers.get('Idempotency-Key')])
      return Promise.resolve({
        data: paymentJson(),
        status: 200,
        statusText: '',
        headers: { 'idempotent-replay': 'true' },
        config,
      })
    }
    expect((await paymentsApi.transfer(payload, key)).replayed).toBe(true)
    await paymentsApi.transfer(payload, key)
    expect(requests[0]).toEqual(requests[1])
  })
  it('retrieves payment with cancellation and validates identity', async () => {
    const controller = new AbortController()
    apiClient.defaults.adapter = (config) => {
      expect(config.signal).toBe(controller.signal)
      return Promise.resolve({
        data: paymentJson(),
        status: 200,
        statusText: '',
        headers: {},
        config,
      })
    }
    expect((await paymentsApi.get(payment.id, controller.signal)).id).toBe(payment.id)
    await expect(paymentsApi.get(payload.sourceAccountId, controller.signal)).rejects.toThrow(
      'Payment identity mismatch',
    )
  })
  it('rejects mismatched payment data and invalid replay metadata', async () => {
    apiClient.defaults.adapter = (config) =>
      Promise.resolve({
        data: paymentJson('12.35'),
        status: 201,
        statusText: '',
        headers: { 'idempotent-replay': 'false' },
        config,
      })
    await expect(paymentsApi.transfer(payload, key)).rejects.toThrow('does not match')
    apiClient.defaults.adapter = (config) =>
      Promise.resolve({ data: paymentJson(), status: 201, statusText: '', headers: {}, config })
    await expect(paymentsApi.transfer(payload, key)).rejects.toThrow('replay metadata')
  })
  it('extracts only a valid payment ID from failure Location without following external URLs', () => {
    const error = (location: string) =>
      new AxiosError('unavailable', '', undefined, undefined, {
        data: '',
        status: 503,
        statusText: '',
        headers: new AxiosHeaders({ location }),
        config: {} as never,
      })
    expect(paymentLocation(error(`http://backend.test/api/payments/${payment.id}`))).toBe(
      payment.id,
    )
    for (const path of [
      'https://outside.test/steal',
      '/api/admin/payments/' + payment.id,
      '/api/payments/not-an-id',
      '/api/payments/' + payment.id + '?token=bad',
    ])
      expect(paymentLocation(error(path))).toBeUndefined()
  })
})
