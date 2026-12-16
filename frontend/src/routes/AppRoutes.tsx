import { lazy } from 'react'
import { Navigate, useRoutes } from 'react-router-dom'
import { RequireAuth } from '@/routes/RequireAuth'
import type { RouteObject } from 'react-router-dom'

const TransferPage = lazy(() =>
  import('@/pages/TransferPage').then((m) => ({ default: m.TransferPage })),
)
const DashboardPage = lazy(() =>
  import('@/pages/DashboardPage').then((m) => ({ default: m.DashboardPage })),
)
const AccountsPage = lazy(() =>
  import('@/pages/AccountsPage').then((m) => ({ default: m.AccountsPage })),
)
const AccountDetailsPage = lazy(() =>
  import('@/pages/AccountDetailsPage').then((m) => ({ default: m.AccountDetailsPage })),
)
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
          { path: 'dashboard', element: <DashboardPage /> },
          { path: 'accounts', element: <AccountsPage /> },
          { path: 'accounts/:id', element: <AccountDetailsPage /> },
          { path: 'transfers', element: <TransferPage /> },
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
