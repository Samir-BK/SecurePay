import type { PropsWithChildren } from 'react'
import { TransferProvider } from '@/context/TransferProvider'
import { FundingProvider } from '@/context/FundingProvider'
export function PaymentProviders({ children }: PropsWithChildren) {
  return (
    <TransferProvider>
      <FundingProvider>{children}</FundingProvider>
    </TransferProvider>
  )
}
