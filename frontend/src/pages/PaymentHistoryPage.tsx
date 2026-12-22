import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import { Link } from 'react-router-dom'
import { EmptyState } from '@/components/EmptyState'
import { LoadingState } from '@/components/LoadingState'
import { PageHeader } from '@/components/PageHeader'
import { HistoryError } from '@/components/HistoryError'
import { HistoryPagination } from '@/components/HistoryPagination'
import { PaymentRefreshNotice } from '@/components/PaymentRefreshNotice'
import { PaymentSummary } from '@/components/PaymentSummary'
import { PaymentRecoveryNotice } from '@/components/PaymentRecoveryNotice'
import { useHistoryPagination, usePaymentHistory } from '@/hooks/useHistory'
import { usePageTitle } from '@/hooks/usePageTitle'
export function PaymentHistoryPage() {
  usePageTitle('Payments')
  const paging = useHistoryPagination()
  const query = usePaymentHistory(paging.page, paging.size)
  return (
    <>
      <PageHeader
        title="Payments"
        description="Payment lifecycle history includes completed, pending and rejected requests. Only completed postings appear in account transaction history."
        action={
          <Button
            disabled={query.isFetching}
            onClick={() => {
              void query.refetch()
            }}
          >
            Refresh payments
          </Button>
        }
      />
      <PaymentRecoveryNotice />
      <PaymentRefreshNotice paused={query.refreshPaused} />
      <Typography color="text.secondary" sx={{ mb: 2 }}>
        Newest first. Account identifiers below are UUIDs; counterparty account numbers are not
        returned.
      </Typography>
      {query.isPending ? (
        <LoadingState label="Loading payments…" />
      ) : query.isError ? (
        <HistoryError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : (
        <>
          {query.data.content.length === 0 ? (
            <EmptyState
              title="No payments on this page"
              description="Refresh or return to an earlier page if you expected a payment. An empty page does not confirm that an uncertain transfer failed."
            />
          ) : (
            <Stack
              component="ul"
              aria-label="Payment history"
              spacing={3}
              sx={{ listStyle: 'none', p: 0, m: 0 }}
            >
              {query.data.content.map((payment) => (
                <Paper component="li" key={payment.id} variant="outlined" sx={{ p: 3 }}>
                  <PaymentSummary payment={payment} showProgress={false} />
                  <Button
                    component={Link}
                    to={`/payments/${payment.id}`}
                    sx={{ mt: 2 }}
                    aria-label={`View payment details ${payment.id}`}
                  >
                    View payment details
                  </Button>
                </Paper>
              ))}
            </Stack>
          )}
          <HistoryPagination
            page={paging.page}
            size={paging.size}
            totalPages={query.data.totalPages}
            totalElements={query.data.totalElements}
            busy={query.isFetching}
            onPage={paging.setPage}
            onSize={paging.setSize}
          />
        </>
      )}
    </>
  )
}
