import Chip from '@mui/material/Chip'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import { DateTime } from '@/components/DateTime'
import { Detail, DetailList } from '@/components/DetailList'
import type { ReviewSummary } from '@/schemas/fraud-review'
import { formatMoney } from '@/utils/money'
export function FraudReviewSummary({ review }: { review: ReviewSummary }) {
  return (
    <Stack spacing={2}>
      <Stack
        direction="row"
        useFlexGap
        spacing={2}
        sx={{ flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between' }}
      >
        <Typography variant="h2" component="p" sx={{ overflowWrap: 'anywhere' }}>
          {formatMoney(review.amount)}
        </Typography>
        <Chip
          label={`Review: ${review.status}`}
          color={
            review.status === 'PENDING'
              ? 'warning'
              : review.status === 'REJECTED'
                ? 'error'
                : 'info'
          }
          variant="outlined"
        />
      </Stack>
      <DetailList>
        <Detail label="Created">
          <DateTime value={review.createdAt} />
        </Detail>
        <Detail label="Payment status">{review.paymentStatus}</Detail>
        <Detail label="Workflow">{review.workflowStage}</Detail>
        <Detail label="Execution">{review.executionStage ?? 'No execution intent'}</Detail>
      </DetailList>
    </Stack>
  )
}
