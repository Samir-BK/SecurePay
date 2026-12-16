import { Suspense } from 'react'
import { useNavigate } from 'react-router-dom'
import { LoadingState } from '@/components/LoadingState'
import { RenderErrorBoundary } from '@/components/RenderErrorBoundary'
import { RouteAccessibility } from '@/components/RouteAccessibility'
import { AppRoutes } from '@/routes/AppRoutes'
import { useAuth } from '@/hooks/useAuth'
export default function App() {
  const navigate = useNavigate()
  const { user } = useAuth()
  return (
    <RenderErrorBoundary
      onRecover={() => {
        void navigate(
          user?.role === 'ADMIN' ? '/admin/funding' : user ? '/transfers' : '/auth/login',
          { replace: true },
        )
      }}
    >
      <RouteAccessibility />
      <Suspense fallback={<LoadingState label="Loading application…" />}>
        <AppRoutes />
      </Suspense>
    </RenderErrorBoundary>
  )
}
