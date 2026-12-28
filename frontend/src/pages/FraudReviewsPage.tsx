import { useState } from 'react'
import { Link } from 'react-router-dom'
import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import { PageHeader } from '@/components/PageHeader'
import { LoadingState } from '@/components/LoadingState'
import { EmptyState } from '@/components/EmptyState'
import { ReviewRequestError } from '@/components/ReviewRequestError'
import { FraudReviewSummary } from '@/components/FraudReviewSummary'
import { FraudReviewFilters } from '@/components/FraudReviewFilters'
import { HistoryPagination } from '@/components/HistoryPagination'
import { useHistoryPagination } from '@/hooks/useHistory'
import { useFraudReviews } from '@/hooks/useFraudReviews'
import { usePageTitle } from '@/hooks/usePageTitle'
import { reviewFiltersSchema } from '@/schemas/fraud-review'
const initial = { status: '', paymentId: '', reviewerId: '', createdFrom: '', createdTo: '' }
export function FraudReviewsPage() {
  usePageTitle('Fraud reviews')
  const paging = useHistoryPagination()
  const [filters, setFilters] = useState(reviewFiltersSchema.parse(initial))
  const query = useFraudReviews(filters, paging.page, paging.size)
  return (
    <>
      <PageHeader
        title="Fraud reviews"
        description="Investigate original model assessments and administrator decisions. Approval is separate from financial completion. Newest reviews first."
        action={
          <Button
            disabled={query.isFetching}
            onClick={() => {
              void query.refetch()
            }}
          >
            Refresh reviews
          </Button>
        }
      />
      <FraudReviewFilters
        initial={initial}
        onApply={(values) => {
          setFilters(reviewFiltersSchema.parse(values))
          paging.setPage(0)
        }}
      />
      {query.isPending ? (
        <LoadingState label="Loading fraud reviews…" />
      ) : query.isError ? (
        <ReviewRequestError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : (
        <>
          {query.data.content.length === 0 ? (
            <EmptyState
              title="No reviews on this page"
              description="Change filters, refresh or return to an earlier page. This is not a statement about an uncertain decision."
            />
          ) : (
            <Stack
              component="ul"
              aria-label="Fraud reviews"
              spacing={2}
              sx={{ listStyle: 'none', p: 0, m: 0 }}
            >
              {query.data.content.map((review) => (
                <Paper component="li" key={review.id} variant="outlined" sx={{ p: 3 }}>
                  <FraudReviewSummary review={review} />
                  <Typography
                    variant="body2"
                    color="text.secondary"
                    sx={{ mt: 1, overflowWrap: 'anywhere' }}
                  >
                    Payment {review.paymentId}
                  </Typography>
                  <Button
                    component={Link}
                    to={`/admin/fraud-reviews/${review.id}`}
                    aria-label={`Investigate review ${review.id}`}
                    sx={{ mt: 2 }}
                  >
                    Investigate review
                  </Button>
                </Paper>
              ))}
            </Stack>
          )}
          <HistoryPagination
            {...paging}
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
