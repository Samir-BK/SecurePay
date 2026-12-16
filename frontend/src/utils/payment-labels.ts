import type { Payment } from '@/schemas/payment'
export function paymentType(type: Payment['type']) {
  return type === 'TRANSFER' ? 'Customer transfer' : 'Simulated funding'
}
