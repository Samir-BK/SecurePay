import { useEffect, useRef, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import Alert from '@mui/material/Alert'
import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import { PageHeader } from '@/components/PageHeader'
import { LoadingState } from '@/components/LoadingState'
import { EmptyState } from '@/components/EmptyState'
import { ReviewRequestError } from '@/components/ReviewRequestError'
import { FraudReviewSummary } from '@/components/FraudReviewSummary'
import { FraudReviewDecisionDialog } from '@/components/FraudReviewDecisionDialog'
import { PaymentSummary } from '@/components/PaymentSummary'
import { useFraudReview } from '@/hooks/useFraudReviews'
import { useReviewDecision } from '@/hooks/useReviewDecision'
import { usePageTitle } from '@/hooks/usePageTitle'
import { accountIdSchema } from '@/schemas/identifiers'
import { formatProbability } from '@/schemas/fraud-review'
import type { DecisionAction } from '@/schemas/fraud-review'
import { formatMoney } from '@/utils/money'
export function FraudReviewDetailsPage() {
  const { id: raw = '' } = useParams()
  return <Investigation key={raw.toLowerCase()} id={raw.toLowerCase()} />
}
function Investigation({ id }: { id: string }) {
  usePageTitle('Fraud investigation')
  const valid = accountIdSchema.safeParse(id).success
  const query = useFraudReview(id, valid)
  const decisions = useReviewDecision()
  const intent = decisions.get(id)
  const lost = decisions.lost(id)
  const [action, setAction] = useState<DecisionAction | null>(null)
  const receipt = useRef<HTMLDivElement>(null)
  const focusReceipt = useRef(false)
  useEffect(() => {
    if (action === null && focusReceipt.current) {
      focusReceipt.current = false
      receipt.current?.focus()
    }
  }, [action])
  return (
    <>
      <PageHeader
        title="Fraud investigation"
        description="The original ML assessment is immutable. A review approval or DONE execution is not proof of a completed payment."
        action={
          <Button component={Link} to="/admin/fraud-reviews">
            Back to reviews
          </Button>
        }
      />
      {lost && (
        <Alert severity="warning">
          An earlier decision outcome is unresolved after reload. The original justification is
          unavailable. Reconcile this review and its audit history with the original administrator;
          do not submit a replacement decision.
        </Alert>
      )}
      {intent && (
        <Alert
          role="status"
          ref={receipt}
          tabIndex={-1}
          severity={intent.phase === 'settled' ? 'info' : 'warning'}
          sx={{ mb: 2 }}
        >
          {intent.phase === 'submitting'
            ? 'Saving the original decision…'
            : intent.phase === 'settled'
              ? `Review decision recorded: ${intent.result?.status}. Payment status at response: ${intent.result?.paymentStatus}. Approval does not guarantee completion.`
              : intent.phase === 'conflict'
                ? 'Decision conflict. Refresh the investigation and inspect audit history. Do not change the original action or justification to force a decision.'
                : intent.phase === 'denied'
                  ? 'Decision unavailable or access denied. The original outcome has not been verified. Reconcile the review before taking further action.'
                  : 'Decision outcome uncertain. It may already be committed. Refresh and reconcile; only retry the original decision as the same administrator.'}
          {intent.phase === 'uncertain' && (
            <Button
              onClick={() => {
                void decisions.retry(id)
              }}
            >
              Retry original decision
            </Button>
          )}
        </Alert>
      )}
      {!valid ? (
        <EmptyState title="Review unavailable" description="The review identifier is invalid." />
      ) : query.isPending ? (
        <LoadingState label="Loading investigation…" />
      ) : query.isError ? (
        <ReviewRequestError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : (
        <Stack spacing={3}>
          <Stack
            direction={{ xs: 'column', sm: 'row' }}
            spacing={2}
            useFlexGap
            sx={{ flexWrap: 'wrap' }}
          >
            <Button
              disabled={query.isFetching}
              onClick={() => {
                void query.refetch()
              }}
            >
              Refresh investigation
            </Button>
            <Button component={Link} to={`/admin/audit-logs?reviewId=${id}`}>
              View correlated audit history
            </Button>
            <Button component={Link} to={`/admin/payments/${query.data.payment.id}`}>
              View payment lifecycle
            </Button>
          </Stack>
          <Paper variant="outlined" sx={{ p: 3 }}>
            <FraudReviewSummary review={query.data.review} />
            <Typography sx={{ mt: 2, whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>
              Decision justification: {query.data.justification ?? 'No administrator decision'}
            </Typography>
            <Typography>Reviewer ID: {query.data.review.reviewerId ?? 'Not decided'}</Typography>
            <Typography>Decided: {query.data.review.decidedAt ?? 'Not decided'}</Typography>
            <Typography>
              Execution attempts: {query.data.execution?.attempts ?? 'No execution intent'}
            </Typography>
            <Typography>
              Next attempt: {query.data.execution?.nextAttemptAt ?? 'Not scheduled'}
            </Typography>
            <Typography>Applied: {query.data.execution?.appliedAt ?? 'Not applied'}</Typography>
          </Paper>
          <Paper variant="outlined" sx={{ p: 3, overflowWrap: 'anywhere' }}>
            <Typography variant="h2">Original ML assessment</Typography>
            <Typography>Outcome: Review required</Typography>
            <Typography>
              Fraud probability: {formatProbability(query.data.assessment.riskProbability)}
            </Typography>
            <Typography>
              Decision threshold: {formatProbability(query.data.assessment.threshold)}
            </Typography>
            <Typography>Model version: {query.data.assessment.modelVersion}</Typography>
            <Typography>Policy version: {query.data.assessment.policyVersion}</Typography>
            <Typography>Assessment ID: {query.data.assessment.id}</Typography>
            <Typography>Assessment generation: {query.data.assessment.generation}</Typography>
            <Typography>Request event ID: {query.data.assessment.requestEventId}</Typography>
            <Typography>Result event ID: {query.data.assessment.resultEventId}</Typography>
            <Typography>Evidence schema: v{query.data.assessment.requestSchemaVersion}</Typography>
            <Typography>
              Sender balance snapshot:{' '}
              {query.data.assessment.senderBalanceSnapshot === null
                ? 'Not supplied (legacy evidence)'
                : formatMoney(query.data.assessment.senderBalanceSnapshot)}
            </Typography>
            <Typography>
              Recipient balance snapshot:{' '}
              {query.data.assessment.recipientBalanceSnapshot === null
                ? 'Not supplied (legacy evidence)'
                : formatMoney(query.data.assessment.recipientBalanceSnapshot)}
            </Typography>
            <Typography>Received: {query.data.assessment.receivedAt}</Typography>
            <Typography>Assessment deadline: {query.data.assessment.deadline}</Typography>
            <Typography color="text.secondary">
              Snapshots are pre-execution balances, not current available funds. Approval does not
              extend the assessment deadline.
            </Typography>
          </Paper>
          <Paper variant="outlined" sx={{ p: 3 }}>
            <Typography variant="h2" sx={{ mb: 2 }}>
              Payment lifecycle
            </Typography>
            <PaymentSummary payment={query.data.payment} />
          </Paper>
          {query.data.review.status === 'PENDING' && (
            <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2}>
              <Button
                variant="contained"
                disabled={
                  !!intent ||
                  lost ||
                  query.data.review.workflowStage !== 'REVIEW_REQUIRED' ||
                  query.data.payment.status !== 'PENDING'
                }
                onClick={() => setAction('approve')}
              >
                Approve review
              </Button>
              <Button
                variant="outlined"
                color="error"
                disabled={
                  !!intent ||
                  lost ||
                  query.data.review.workflowStage !== 'REVIEW_REQUIRED' ||
                  query.data.payment.status !== 'PENDING'
                }
                onClick={() => setAction('reject')}
              >
                Reject review
              </Button>
            </Stack>
          )}
          {action && (
            <FraudReviewDecisionDialog
              action={action}
              reviewId={id}
              paymentId={query.data.payment.id}
              amount={query.data.payment.amount}
              busy={intent?.phase === 'submitting'}
              onCancel={() => setAction(null)}
              onConfirm={async (reason) => {
                await decisions.confirm({
                  reviewId: id,
                  paymentId: query.data.payment.id,
                  action,
                  justification: reason,
                })
                focusReceipt.current = true
                setAction(null)
              }}
            />
          )}
        </Stack>
      )}
    </>
  )
}
