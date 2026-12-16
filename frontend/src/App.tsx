import { Suspense } from 'react'
import { LoadingState } from '@/components/LoadingState'
import { AppRoutes } from '@/routes/AppRoutes'

export default function App() {
  return (
    <Suspense fallback={<LoadingState label="Loading application…" />}>
      <AppRoutes />
    </Suspense>
  )
}
