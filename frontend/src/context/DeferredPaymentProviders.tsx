import { lazy, Suspense, useState } from 'react'
import type { PropsWithChildren } from 'react'
import { useAuth } from '@/hooks/useAuth'
import { LoadingState } from '@/components/LoadingState'
const PaymentProviders = lazy(() =>
  import('@/context/PaymentProviders').then((m) => ({ default: m.PaymentProviders })),
)
export function DeferredPaymentProviders({ children }: PropsWithChildren) {
  const { user } = useAuth()
  const [started, setStarted] = useState(false)
  if (user && !started) setStarted(true)
  // Once mounted, retain financial intents through navigation and same-actor re-login.
  if (!started && !user) return children
  return (
    <Suspense fallback={<LoadingState label="Preparing your workspace…" />}>
      <PaymentProviders>{children}</PaymentProviders>
    </Suspense>
  )
}
