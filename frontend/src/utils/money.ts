// Exact EUR arithmetic: no monetary value passes through a JavaScript number.
export function parseBalance(value: string): bigint {
  if (!/^(0|[1-9]\d{0,16})(\.\d{1,2})?$/.test(value)) throw new Error('Invalid account balance')
  const [whole = '', fraction = ''] = value.split('.')
  return BigInt(whole) * 100n + BigInt(fraction.padEnd(2, '0'))
}
export function sumBalances(values: readonly bigint[]): bigint {
  return values.reduce((total, value) => total + value, 0n)
}
const formatter = new Intl.NumberFormat('en-IE', {
  style: 'currency',
  currency: 'EUR',
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
})
export function formatMoney(minor: bigint): string {
  if (minor < 0n) throw new Error('Invalid account balance')
  return formatter
    .formatToParts(minor / 100n)
    .map((part) =>
      part.type === 'fraction' ? (minor % 100n).toString().padStart(2, '0') : part.value,
    )
    .join('')
}

export function decimalMoney(minor: bigint): string {
  if (minor <= 0n || minor > 9999999999999999999n) throw new Error('Invalid transfer amount')
  return `${minor / 100n}.${(minor % 100n).toString().padStart(2, '0')}`
}
