import { lazy } from 'react'
import { useRoutes } from 'react-router-dom'
import type { RouteObject } from 'react-router-dom'
import { AppLayout } from '@/layouts/AppLayout'
const InitializationPage = lazy(() =>
  import('@/pages/InitializationPage').then((module) => ({ default: module.InitializationPage })),
)
const NotFoundPage = lazy(() =>
  import('@/pages/NotFoundPage').then((module) => ({ default: module.NotFoundPage })),
)

const routes: RouteObject[] = [
  {
    element: <AppLayout />,
    children: [
      { index: true, element: <InitializationPage /> },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
]

export function AppRoutes() {
  return useRoutes(routes)
}
