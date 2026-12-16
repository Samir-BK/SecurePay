import { lazy } from 'react'
import { Navigate, useRoutes } from 'react-router-dom'
import { RequireAuth } from '@/routes/RequireAuth'
import type { RouteObject } from 'react-router-dom'

const CustomerLayout = lazy(() =>
  import('@/layouts/CustomerLayout').then((m) => ({ default: m.CustomerLayout })),
)
const AdminLayout = lazy(() =>
  import('@/layouts/AdminLayout').then((m) => ({ default: m.AdminLayout })),
)
const AuthLayout = lazy(() =>
  import('@/layouts/AuthLayout').then((m) => ({ default: m.AuthLayout })),
)
const WorkspacePage = lazy(() =>
  import('@/pages/WorkspacePage').then((m) => ({ default: m.WorkspacePage })),
)
const AuthPage = lazy(() => import('@/pages/AuthPage').then((m) => ({ default: m.AuthPage })))
const NotFoundPage = lazy(() =>
  import('@/pages/NotFoundPage').then((m) => ({ default: m.NotFoundPage })),
)

const routes: RouteObject[] = [
  { path: '/login', element: <Navigate to="/auth/login" replace /> },
  { path: '/register', element: <Navigate to="/auth/register" replace /> },
  {
    path: '/auth',
    element: <AuthLayout />,
    children: [
      { index: true, element: <Navigate to="/auth/login" replace /> },
      { path: 'login', element: <AuthPage mode="login" /> },
      { path: 'register', element: <AuthPage mode="register" /> },
      { path: '*', element: <NotFoundPage home="/auth/login" /> },
    ],
  },
  {
    element: <RequireAuth role="ADMIN" />,
    children: [
      {
        path: '/admin',
        element: <AdminLayout />,
        children: [
          { index: true, element: <Navigate to="/admin/dashboard" replace /> },
          { path: 'dashboard', element: <WorkspacePage page="adminDashboard" /> },
          { path: 'funding', element: <WorkspacePage page="funding" /> },
          { path: '*', element: <NotFoundPage home="/admin/dashboard" /> },
        ],
      },
    ],
  },
  {
    element: <RequireAuth role="CUSTOMER" />,
    children: [
      {
        path: '/',
        element: <CustomerLayout />,
        children: [
          { index: true, element: <Navigate to="/dashboard" replace /> },
          { path: 'dashboard', element: <WorkspacePage page="dashboard" /> },
          { path: 'accounts', element: <WorkspacePage page="accounts" /> },
          { path: 'transfers', element: <WorkspacePage page="transfers" /> },
          { path: 'payments', element: <WorkspacePage page="payments" /> },
          { path: '*', element: <NotFoundPage /> },
        ],
      },
    ],
  },
]

export function AppRoutes() {
  return useRoutes(routes)
}
