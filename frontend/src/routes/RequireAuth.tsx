import { Navigate, Outlet, useLocation } from 'react-router-dom'
import { useAuth } from '@/hooks/useAuth'
import { LoadingState } from '@/components/LoadingState'
export function RequireAuth({ role }: { role: 'CUSTOMER' | 'ADMIN' }) {
  const { user, busy } = useAuth()
  const location = useLocation()
  if (busy) return <LoadingState label="Checking session…" />
  if (!user) return <Navigate to="/auth/login" state={{ from: location.pathname }} replace />
  if (user.role !== role)
    return <Navigate to={user.role === 'ADMIN' ? '/admin/dashboard' : '/dashboard'} replace />
  return <Outlet />
}
