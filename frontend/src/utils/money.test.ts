import { describe, expect, it } from 'vitest'
import { formatMoney, parseBalance, sumBalances } from '@/utils/money'
describe('exact monetary arithmetic', () => {
  it.each([
    ['0', 0n],
    ['0.01', 1n],
    ['1.2', 120n],
    ['99999999999999999.99', 9999999999999999999n],
  ])('parses %s exactly', (raw, expected) => {
    expect(parseBalance(raw)).toBe(expected)
  })
  it('adds cents without floating point loss', () => {
    expect(sumBalances([parseBalance('0.10'), parseBalance('0.20')])).toBe(30n)
    expect(formatMoney(30n)).toBe('€0.30')
  })
  it('formats database maximum and aggregate above it without rounding', () => {
    const max = parseBalance('99999999999999999.99')
    expect(formatMoney(max)).toBe('€99,999,999,999,999,999.99')
    expect(formatMoney(sumBalances([max, max]))).toBe('€199,999,999,999,999,999.98')
  })
  it.each(['-1.00', '1.001', 'NaN', 'Infinity', '1e20', '', '01.00', '100000000000000000.00'])(
    'rejects invalid database balance %s',
    (value) => {
      expect(() => parseBalance(value)).toThrow()
    },
  )
  it('rejects negative formatting', () => {
    expect(() => formatMoney(-1n)).toThrow()
  })
})
