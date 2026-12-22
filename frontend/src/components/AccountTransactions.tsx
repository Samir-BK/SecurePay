import Box from '@mui/material/Box'
import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import { Link } from 'react-router-dom'
import { EmptyState } from '@/components/EmptyState'
import { LoadingState } from '@/components/LoadingState'
import { HistoryError } from '@/components/HistoryError'
import { HistoryPagination } from '@/components/HistoryPagination'
import { paymentType } from '@/utils/payment-labels'
import { useHistoryPagination, useTransactions } from '@/hooks/useHistory'
import { formatMoney } from '@/utils/money'
export function AccountTransactions({ accountId }: { accountId: string }) {
  const paging = useHistoryPagination()
  const query = useTransactions(accountId, paging.page, paging.size)
  return (
    <Box component="section" aria-labelledby="transactions-heading" sx={{ mt: 5 }}>
      <Stack
        direction={{ xs: 'column', sm: 'row' }}
        spacing={2}
        sx={{ justifyContent: 'space-between', mb: 2 }}
      >
        <Typography component="h2" id="transactions-heading" variant="h3">
          Account transactions
        </Typography>
        <Button
          disabled={query.isFetching}
          onClick={() => {
            void query.refetch()
          }}
        >
          Refresh transactions
        </Button>
      </Stack>
      <Typography color="text.secondary" sx={{ mb: 3 }}>
        Completed ledger postings only, newest first. Pending and rejected payments do not appear
        here. Amounts are not running balances.
      </Typography>
      {query.isPending ? (
        <LoadingState label="Loading transactions…" />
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
              title="No completed transactions on this page"
              description="Pending or rejected payment requests may still appear in payment history."
              action={
                <Button component={Link} to="/payments">
                  View payment history
                </Button>
              }
            />
          ) : (
            <Stack
              component="ul"
              aria-label="Account transactions"
              spacing={2}
              sx={{ listStyle: 'none', p: 0, m: 0 }}
            >
              {query.data.content.map((row) => (
                <Paper
                  component="li"
                  variant="outlined"
                  key={row.id}
                  sx={{ p: 3, overflowWrap: 'anywhere' }}
                >
                  <Typography component="h3" variant="h3">
                    {row.side === 'CREDIT' ? 'Incoming · Credit' : 'Outgoing · Debit'}
                  </Typography>
                  <Typography sx={{ mt: 1 }}>
                    {row.side === 'CREDIT' ? '+' : '−'}
                    {formatMoney(row.amount)} · {row.currency}
                  </Typography>
                  <Typography>{paymentType(row.type)}</Typography>
                  <Typography>Account ID: {row.accountId}</Typography>
                  <Typography>Transaction ID: {row.id}</Typography>
                  <Typography>
                    <time dateTime={row.createdAt}>
                      {new Date(row.createdAt).toLocaleString('en-IE')}
                    </time>
                  </Typography>
                  <Button
                    component={Link}
                    to={`/payments/${row.paymentId}`}
                    aria-label={`View payment details ${row.paymentId}`}
                    sx={{ mt: 2 }}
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
    </Box>
  )
}
