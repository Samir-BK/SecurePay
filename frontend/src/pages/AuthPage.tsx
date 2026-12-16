import { EmptyState } from '@/components/EmptyState'
import { PageHeader } from '@/components/PageHeader'
import { usePageTitle } from '@/hooks/usePageTitle'

export function AuthPage({ mode }: { mode: 'login' | 'register' }) {
  const title = mode === 'login' ? 'Sign in' : 'Create account'
  usePageTitle(title)
  return (
    <>
      <PageHeader
        title={title}
        eyebrow="Welcome to SecurePay"
        description={
          mode === 'login'
            ? 'Access your financial workspace.'
            : 'Your financial workspace starts here.'
        }
      />
      <EmptyState
        title={mode === 'login' ? 'Sign-in form coming soon' : 'Registration form coming soon'}
        description="This page is a preview. Sign-in and registration will be available in a future update."
      />
    </>
  )
}
