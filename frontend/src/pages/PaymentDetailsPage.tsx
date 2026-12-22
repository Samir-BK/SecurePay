import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import { Link, useParams } from 'react-router-dom'
import { EmptyState } from '@/components/EmptyState'
import { LoadingState } from '@/components/LoadingState'
import { PageHeader } from '@/components/PageHeader'
import { HistoryError } from '@/components/HistoryError'
import { PaymentRefreshNotice } from '@/components/PaymentRefreshNotice'
import { PaymentSummary } from '@/components/PaymentSummary'
import { PaymentRecoveryNotice } from '@/components/PaymentRecoveryNotice'
import { usePayment } from '@/hooks/useHistory'
import { usePageTitle } from '@/hooks/usePageTitle'
import { accountIdSchema } from '@/schemas/account'
export function PaymentDetailsPage() {
  usePageTitle('Payment details')
  const { id = '' } = useParams()
  const valid = accountIdSchema.safeParse(id).success
  const query = usePayment(id, valid)
  return (
    <>
      <PageHeader
        title="Payment details"
        description="This is a payment lifecycle record, not a running account balance."
        action={
          <Button component={Link} to="/payments">
            Back to payments
          </Button>
        }
      />
      <PaymentRecoveryNotice />
      <PaymentRefreshNotice paused={query.refreshPaused} />
      {!valid ? (
        <EmptyState
          title="Payment unavailable"
          description="This payment could not be found or is not available to you."
        />
      ) : query.isPending ? (
        <LoadingState label="Loading payment…" />
      ) : query.isError ? (
        <HistoryError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : (
        <Paper variant="outlined" sx={{ p: 3 }}>
          <PaymentSummary payment={query.data} showProgress />
          <Button
            disabled={query.isFetching}
            onClick={() => {
              void query.refetch()
            }}
            sx={{ mt: 3 }}
          >
            Refresh payment
          </Button>
        </Paper>
      )}
    </>
  )
}
