import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import { Link, useParams } from 'react-router-dom'
import { PageHeader } from '@/components/PageHeader'
import { LoadingState } from '@/components/LoadingState'
import { EmptyState } from '@/components/EmptyState'
import { PaymentSummary } from '@/components/PaymentSummary'
import { FundingRecoveryNotice } from '@/components/FundingRecoveryNotice'
import { AdminRequestError } from '@/components/AdminRequestError'
import { useAdminPayment } from '@/hooks/useAdmin'
import { usePageTitle } from '@/hooks/usePageTitle'
import { accountIdSchema } from '@/schemas/account'
export function AdminPaymentDetailsPage() {
  usePageTitle('Administrator payment details')
  const { id = '' } = useParams()
  const valid = accountIdSchema.safeParse(id).success
  const query = useAdminPayment(id, valid)
  return (
    <>
      <PageHeader
        title="Administrator payment details"
        description="Inspect the payment lifecycle record. Simulated funding creates test ledger money only."
        action={
          <Button component={Link} to="/admin/dashboard">
            Back to admin dashboard
          </Button>
        }
      />
      <FundingRecoveryNotice />
      {!valid ? (
        <EmptyState
          title="Payment unavailable"
          description="This payment could not be found or is not available to you."
        />
      ) : query.isPending ? (
        <LoadingState label="Loading administrator payment…" />
      ) : query.isError ? (
        <AdminRequestError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : (
        <Paper variant="outlined" sx={{ p: 3 }}>
          <PaymentSummary payment={query.data} />
          <Button
            disabled={query.isFetching}
            onClick={() => {
              void query.refetch()
            }}
            sx={{ mt: 3 }}
          >
            Refresh administrator payment
          </Button>
        </Paper>
      )}
    </>
  )
}
