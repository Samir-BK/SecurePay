import Box from '@mui/material/Box'
import Paper from '@mui/material/Paper'
import Typography from '@mui/material/Typography'
import { AccountCards } from '@/components/AccountCards'
import { AccountError } from '@/components/AccountError'
import { CreateAccountDialog } from '@/components/CreateAccountDialog'
import { EmptyState } from '@/components/EmptyState'
import { LoadingState } from '@/components/LoadingState'
import { PageHeader } from '@/components/PageHeader'
import { useAccounts } from '@/hooks/useAccounts'
import { useAuth } from '@/hooks/useAuth'
import { usePageTitle } from '@/hooks/usePageTitle'
import { formatMoney, sumBalances } from '@/utils/money'
export function DashboardPage() {
  usePageTitle('Dashboard')
  const { user } = useAuth()
  const query = useAccounts()
  return (
    <>
      <PageHeader
        title="Dashboard"
        description={`Welcome, ${user?.firstName ?? ''} ${user?.lastName ?? ''}.`}
        action={<CreateAccountDialog />}
      />
      <Typography color="text.secondary" sx={{ mb: 3, overflowWrap: 'anywhere' }}>
        {user?.email}
      </Typography>
      {query.isPending ? (
        <LoadingState label="Loading dashboard…" />
      ) : query.isError ? (
        <AccountError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : (
        <>
          <Box
            sx={{
              display: 'grid',
              gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, minmax(0, 1fr))' },
              gap: 3,
              mb: 4,
            }}
          >
            <Paper variant="outlined" sx={{ p: 3 }}>
              <Typography component="h2" variant="h3">
                Total balance
              </Typography>
              <Typography component="p" variant="h2" sx={{ mt: 2, overflowWrap: 'anywhere' }}>
                {formatMoney(sumBalances(query.data.map((account) => account.balance)))}
              </Typography>
              <Typography color="text.secondary">EUR · All account statuses</Typography>
            </Paper>
            <Paper variant="outlined" sx={{ p: 3 }}>
              <Typography component="h2" variant="h3">
                Account count
              </Typography>
              <Typography component="p" variant="h2" sx={{ mt: 2 }}>
                {query.data.length}
              </Typography>
            </Paper>
          </Box>
          {query.data.length === 0 ? (
            <EmptyState
              title="No accounts yet"
              description="Create your first EUR account to get started."
            />
          ) : (
            <AccountCards accounts={query.data} />
          )}
        </>
      )}
    </>
  )
}
