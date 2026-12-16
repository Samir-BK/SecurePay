import { describe, expect, it } from 'vitest'
import { parse } from 'lossless-json'
import { transferSchema } from '@/schemas/transfer'
import { paymentSchema } from '@/schemas/payment'
import { payload, paymentJson } from '@/test/payments'
import { decimalMoney, parseBalance } from '@/utils/money'
describe('transfer contracts', () => {
  it.each(['0.01', '12.34', '99999999999999999.99'])(
    'accepts exact positive amount %s',
    (amount) => {
      expect(transferSchema.safeParse({ ...payload, amount }).success).toBe(true)
      expect(decimalMoney(parseBalance(amount))).toBe(amount)
    },
  )
  it.each(['0', '-1', '1.001', '1e2', '1,00', ' 1.00 ', 'NaN', '100000000000000000', ''])(
    'rejects invalid amount %s',
    (amount) => {
      expect(transferSchema.safeParse({ ...payload, amount }).success).toBe(false)
    },
  )
  it('requires a distinct recipient UUID, not an account number', () => {
    for (const destinationAccountId of [
      payload.sourceAccountId,
      payload.sourceAccountId.toUpperCase(),
      '00012345678901234567',
      'invalid',
    ])
      expect(transferSchema.safeParse({ ...payload, destinationAccountId }).success).toBe(false)
  })
  it('normalizes UUID case and recipient whitespace', () => {
    expect(
      transferSchema.parse({
        ...payload,
        destinationAccountId: ` ${payload.destinationAccountId.toUpperCase()} `,
      }).destinationAccountId,
    ).toBe(payload.destinationAccountId)
  })
  it('parses completed, pending and rejected lifecycle contracts with exact money', () => {
    expect(paymentSchema.parse(parse(paymentJson('99999999999999999.99'))).amount).toBe(
      9999999999999999999n,
    )
    expect(
      paymentSchema.parse(parse(paymentJson('12.34', { status: 'PENDING', completedAt: null })))
        .status,
    ).toBe('PENDING')
    expect(
      paymentSchema.parse(
        parse(
          paymentJson('12.34', {
            status: 'REJECTED',
            failureCode: 'INSUFFICIENT_FUNDS',
            completedAt: null,
          }),
        ),
      ).status,
    ).toBe('REJECTED')
  })
  it('rejects inconsistent lifecycle and fractional cents', () => {
    expect(paymentSchema.safeParse(parse(paymentJson('1.001'))).success).toBe(false)
    expect(
      paymentSchema.safeParse(
        parse(paymentJson('12.34', { status: 'REJECTED', failureCode: 'INSUFFICIENT_FUNDS' })),
      ).success,
    ).toBe(false)
  })
})
