import { afterEach, expect, it, vi } from 'vitest'
import { parse } from 'lossless-json'
import { paymentSchema, paymentLifecycle } from '@/schemas/payment'
import { paymentsApi } from '@/api/payments'
import { apiClient } from '@/api/client'
import { payment, payload, paymentJson } from '@/test/payments'
const pending = { status: 'PENDING' as const, completedAt: null }
afterEach(() => vi.restoreAllMocks())
it.each(['PROCESSING', 'UNDER_REVIEW'] as const)(
  'parses safe pending lifecycle %s exactly',
  (lifecycleStatus) => {
    const raw = paymentJson('99999999999999999.99', { ...pending, lifecycleStatus })
    const value = paymentSchema.parse(parse(raw))
    expect(value.amount).toBe(9999999999999999999n)
    expect(paymentLifecycle(value)).toBe(lifecycleStatus)
  },
)
it.each(['PENDING', 'COMPLETED', 'REJECTED'] as const)(
  'retains older response compatibility for %s',
  (status) => {
    const value = paymentSchema.parse(
      parse(
        paymentJson('12.34', {
          status,
          completedAt: status === 'COMPLETED' ? payment.completedAt : null,
          failureCode: status === 'REJECTED' ? 'INSUFFICIENT_FUNDS' : null,
        }),
      ),
    )
    expect(paymentLifecycle(value)).toBe(
      status === 'PENDING' ? 'PROCESSING' : status === 'REJECTED' ? 'UNSUCCESSFUL' : 'COMPLETED',
    )
  },
)
it.each([
  ['PENDING', 'COMPLETED'],
  ['COMPLETED', 'UNDER_REVIEW'],
  ['REJECTED', 'PROCESSING'],
  ['PENDING', 'APPROVED'],
] as const)('rejects contradictory or unsupported lifecycle %s/%s', (status, lifecycleStatus) => {
  const raw = paymentJson('12.34', {
    status,
    completedAt: status === 'COMPLETED' ? payment.completedAt : null,
    failureCode: status === 'REJECTED' ? 'INSUFFICIENT_FUNDS' : null,
  })
  const enriched = raw.replace(/}$/, `,"lifecycleStatus":"${lifecycleStatus}"}`)
  expect(() => paymentSchema.parse(parse(enriched))).toThrow()
})
it('reads lifecycle through existing GET and preserves the exact transfer key and payload', async () => {
  const raw = paymentJson('12.34', { ...pending, lifecycleStatus: 'UNDER_REVIEW' })
  vi.spyOn(apiClient, 'get').mockResolvedValue({ data: raw })
  expect((await paymentsApi.get(payment.id)).lifecycleStatus).toBe('UNDER_REVIEW')
  const post = vi
    .spyOn(apiClient, 'post')
    .mockResolvedValue({ data: raw, status: 200, headers: { 'idempotent-replay': 'true' } })
  const key = '550e8400-e29b-41d4-a716-446655440099'
  const result = await paymentsApi.transfer(payload, key)
  expect(result.replayed).toBe(true)
  expect(result.payment.status).toBe('PENDING')
  expect(post.mock.calls[0]?.[2]?.headers).toHaveProperty('Idempotency-Key', key)
  expect(post.mock.calls[0]?.[1]).toContain('"amount":12.34')
})
it('projects only safe payment fields from unexpected response extras', () => {
  const raw = paymentJson().replace(
    /}$/,
    ',"riskProbability":0.9,"threshold":0.25,"justification":"private","auditLogs":[],"modelVersion":"private"}',
  )
  const value = paymentSchema.parse(parse(raw))
  expect(value).not.toHaveProperty('riskProbability')
  expect(value).not.toHaveProperty('threshold')
  expect(value).not.toHaveProperty('justification')
  expect(value).not.toHaveProperty('auditLogs')
  expect(value).not.toHaveProperty('modelVersion')
})
