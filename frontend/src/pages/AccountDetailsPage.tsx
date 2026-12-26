import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import Typography from '@mui/material/Typography'
import { Link, useParams } from 'react-router-dom'
import { AccountTransactions } from '@/components/AccountTransactions'
import { AccountError } from '@/components/AccountError'
import { CopyAccountId } from '@/components/CopyAccountId'
import { EmptyState } from '@/components/EmptyState'
import { LoadingState } from '@/components/LoadingState'
import { PageHeader } from '@/components/PageHeader'
import { StatusChip } from '@/components/StatusChip'
import { useAccount } from '@/hooks/useAccounts'
import { usePageTitle } from '@/hooks/usePageTitle'
import { accountIdSchema } from '@/schemas/account'
import { formatMoney } from '@/utils/money'
export function AccountDetailsPage() {
  usePageTitle('Account details')
  const { id = '' } = useParams()
  const valid = accountIdSchema.safeParse(id).success
  const query = useAccount(id, valid)
  return (
    <>
      <PageHeader
        title="Account details"
        action={
          <Button component={Link} to="/accounts">
            Back to accounts
          </Button>
        }
      />
      {!valid ? (
        <EmptyState
          title="Account unavailable"
          description="This account could not be found or is not available to you."
        />
      ) : query.isPending ? (
        <LoadingState label="Loading account…" />
      ) : query.isError ? (
        <AccountError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : (
        <>
          <Paper variant="outlined" sx={{ p: { xs: 3, md: 4 } }}>
            <StatusChip status={query.data.status} />
            <Typography
              component="dl"
              sx={{
                m: 0,
                mt: 3,
                '& dt': { color: 'text.secondary', mt: 2 },
                '& dd': { m: 0, mt: 0.5, overflowWrap: 'anywhere' },
              }}
            >
              <dt>Account number</dt>
              <dd style={{ fontFamily: 'monospace' }}>{query.data.accountNumber}</dd>
              <dt>Account ID</dt>
              <dd>
                <CopyAccountId key={query.data.id} id={query.data.id} />
              </dd>
              <dt>Balance</dt>
              <dd>{formatMoney(query.data.balance)}</dd>
              <dt>Currency</dt>
              <dd>{query.data.currency}</dd>
              <dt>Created</dt>
              <dd>
                <time dateTime={query.data.createdAt}>
                  {new Date(query.data.createdAt).toLocaleString('en-IE')}
                </time>
              </dd>
              <dt>Last updated</dt>
              <dd>
                <time dateTime={query.data.updatedAt}>
                  {new Date(query.data.updatedAt).toLocaleString('en-IE')}
                </time>
              </dd>
            </Typography>
          </Paper>
          <AccountTransactions key={query.data.id} accountId={query.data.id} />
        </>
      )}
    </>
  )
}
