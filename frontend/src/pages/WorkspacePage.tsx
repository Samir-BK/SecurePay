import { EmptyState } from '@/components/EmptyState'
import { PageHeader } from '@/components/PageHeader'
import { usePageTitle } from '@/hooks/usePageTitle'

const pages = {
  dashboard: {
    title: 'Dashboard',
    description: 'A clear view of your accounts and activity.',
    emptyTitle: 'Your overview will appear here',
    emptyDescription: 'Balances and recent activity will be available in a future update.',
    admin: false,
  },
  accounts: {
    title: 'Accounts',
    description: 'Your accounts, together in one place.',
    emptyTitle: 'Account management is coming soon',
    emptyDescription:
      'Account creation and account details will be available here in a future update.',
    admin: false,
  },
  transfers: {
    title: 'Transfers',
    description: 'Move between accounts with confidence.',
    emptyTitle: 'Transfers are coming soon',
    emptyDescription:
      'Transfer forms and payment confirmations will be available in a future update.',
    admin: false,
  },
  payments: {
    title: 'Payments',
    description: 'Keep track of payment activity.',
    emptyTitle: 'Payment activity will appear here',
    emptyDescription: 'Payment history and details will be available in a future update.',
    admin: false,
  },
  adminDashboard: {
    title: 'Admin dashboard',
    description: 'A workspace for platform administration.',
    emptyTitle: 'Your admin workspace is taking shape',
    emptyDescription: 'Administrative summaries and tools will be available in a future update.',
    admin: true,
  },
  funding: {
    title: 'Funding',
    description: 'Tools for simulated account funding.',
    emptyTitle: 'Funding controls are coming soon',
    emptyDescription: 'Simulated funding forms will be available in a future update.',
    admin: true,
  },
}

export function WorkspacePage({ page }: { page: keyof typeof pages }) {
  const content = pages[page]
  usePageTitle(content.title)
  return (
    <>
      <PageHeader
        title={content.title}
        description={content.description}
        eyebrow={content.admin ? 'Admin workspace' : 'Customer workspace'}
      />
      <EmptyState title={content.emptyTitle} description={content.emptyDescription} />
    </>
  )
}
