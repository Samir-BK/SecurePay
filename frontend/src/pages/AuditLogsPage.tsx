import { useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import { DateTime } from '@/components/DateTime'
import { Detail, DetailList, TechnicalDetails } from '@/components/DetailList'
import { PageHeader } from '@/components/PageHeader'
import { LoadingState } from '@/components/LoadingState'
import { EmptyState } from '@/components/EmptyState'
import { ReviewRequestError } from '@/components/ReviewRequestError'
import { FraudReviewFilters } from '@/components/FraudReviewFilters'
import { HistoryPagination } from '@/components/HistoryPagination'
import { useHistoryPagination } from '@/hooks/useHistory'
import { useAuditLogs } from '@/hooks/useFraudReviews'
import { usePageTitle } from '@/hooks/usePageTitle'
import { auditFiltersSchema } from '@/schemas/fraud-review'
export function AuditLogsPage() {
  const [params] = useSearchParams()
  const initialReview = params.get('reviewId') ?? ''
  return <AuditHistory key={initialReview} initialReview={initialReview} />
}
function AuditHistory({ initialReview }: { initialReview: string }) {
  usePageTitle('Audit history')
  const [initial] = useState(() => ({
    reviewId: initialReview,
    paymentId: '',
    actorId: '',
    action: '',
    recordedFrom: '',
    recordedTo: '',
  }))
  const [filters, setFilters] = useState(initial)
  const paging = useHistoryPagination()
  const parsed = auditFiltersSchema.safeParse(filters)
  const query = useAuditLogs(
    parsed.success ? parsed.data : auditFiltersSchema.parse({ ...initial, reviewId: '' }),
    paging.page,
    paging.size,
    parsed.success,
  )
  return (
    <>
      <PageHeader
        title="Audit history"
        description="Append-only review creation and decision history, newest first. Historical actor identity does not assert current eligibility."
        action={
          <Button
            disabled={!parsed.success || query.isFetching}
            onClick={() => {
              void query.refetch()
            }}
          >
            Refresh audit history
          </Button>
        }
      />
      <FraudReviewFilters
        audit
        initial={initial}
        onApply={(values) => {
          setFilters(auditFiltersSchema.parse(values))
          paging.setPage(0)
        }}
      />
      {!parsed.success ? (
        <EmptyState
          title="Invalid audit filters"
          description="Correct the filter values and apply them before loading history."
        />
      ) : query.isPending ? (
        <LoadingState label="Loading audit history…" />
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
              title="No audit records on this page"
              description="Change filters or return to an earlier page. Viewing history does not resolve an uncertain decision."
            />
          ) : (
            <Stack
              component="ul"
              aria-label="Audit records"
              spacing={2}
              sx={{ listStyle: 'none', p: 0, m: 0 }}
            >
              {query.data.content.map((row) => (
                <Paper component="li" key={row.id} variant="outlined" sx={{ p: 3 }}>
                  <Stack
                    direction="row"
                    useFlexGap
                    spacing={2}
                    sx={{ flexWrap: 'wrap', justifyContent: 'space-between', mb: 2 }}
                  >
                    <Typography variant="h3" component="p">
                      {row.action.replaceAll('_', ' ')}
                    </Typography>
                    <Typography color="text.secondary">
                      <DateTime value={row.recordedAt} />
                    </Typography>
                  </Stack>
                  <DetailList>
                    <Detail label="Review transition">
                      {row.previousStatus ?? 'Not previously present'} → {row.newStatus}
                    </Detail>
                    <Detail label="Actor">
                      {row.actorType} · {row.actorRole ?? 'No historical role'}
                    </Detail>
                    <Detail label="Justification">
                      {row.justification ?? 'No decision justification'}
                    </Detail>
                  </DetailList>
                  <TechnicalDetails>
                    <Detail label="Audit ID">{row.id}</Detail>
                    <Detail label="Review ID">{row.reviewId}</Detail>
                    <Detail label="Payment ID">{row.paymentId}</Detail>
                    <Detail label="Assessment ID">{row.assessmentId}</Detail>
                    <Detail label="Source event ID">{row.sourceEventId}</Detail>
                    <Detail label="Actor ID">{row.actorId ?? 'No human actor'}</Detail>
                  </TechnicalDetails>
                  <Button component={Link} to={`/admin/fraud-reviews/${row.reviewId}`}>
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
