import Chip from '@mui/material/Chip'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import type { ReviewSummary } from '@/schemas/fraud-review'
import { formatMoney } from '@/utils/money'
export function FraudReviewSummary({ review }: { review: ReviewSummary }) {
  return (
    <Stack spacing={1} sx={{ overflowWrap: 'anywhere' }}>
      <Typography variant="h3" component="p">
        {formatMoney(review.amount)}
      </Typography>
      <Chip
        sx={{ alignSelf: 'flex-start' }}
        label={`Review: ${review.status}`}
        color={
          review.status === 'PENDING' ? 'warning' : review.status === 'REJECTED' ? 'error' : 'info'
        }
        variant="outlined"
      />
      <Typography>Review ID: {review.id}</Typography>
      <Typography>Payment ID: {review.paymentId}</Typography>
      <Typography>Payment status: {review.paymentStatus}</Typography>
      <Typography>Workflow: {review.workflowStage}</Typography>
      <Typography>Execution: {review.executionStage ?? 'No execution intent'}</Typography>
      <Typography>
        Created:{' '}
        <time dateTime={review.createdAt}>
          {new Date(review.createdAt).toLocaleString('en-IE')}
        </time>
      </Typography>
    </Stack>
  )
}
