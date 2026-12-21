import Button from '@mui/material/Button'
import Dialog from '@mui/material/Dialog'
import DialogTitle from '@mui/material/DialogTitle'
import DialogContent from '@mui/material/DialogContent'
import DialogActions from '@mui/material/DialogActions'
import TextField from '@mui/material/TextField'
import Typography from '@mui/material/Typography'
import { formatMoney } from '@/utils/money'
import { useZodForm } from '@/hooks/useZodForm'
import { reviewDecisionSchema } from '@/schemas/fraud-review'
import type { DecisionAction } from '@/schemas/fraud-review'
export function FraudReviewDecisionDialog({
  action,
  reviewId,
  paymentId,
  amount,
  busy,
  onCancel,
  onConfirm,
}: {
  action: DecisionAction
  reviewId: string
  paymentId: string
  amount: bigint
  busy: boolean
  onCancel: () => void
  onConfirm: (reason: string) => Promise<void>
}) {
  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useZodForm(reviewDecisionSchema, { defaultValues: { justification: '' } })
  const { ref, ...justificationField } = register('justification')
  const working = busy || isSubmitting
  return (
    <Dialog
      open
      fullWidth
      maxWidth="sm"
      aria-labelledby="review-decision-title"
      aria-describedby="review-decision-description"
      onClose={() => {
        if (!working) onCancel()
      }}
    >
      <form
        onSubmit={(event) => {
          void handleSubmit(async (v) => {
            await onConfirm(v.justification)
          })(event)
        }}
        noValidate
      >
        <DialogTitle id="review-decision-title">
          {action === 'approve' ? 'Approve' : 'Reject'} review?
        </DialogTitle>
        <DialogContent>
          <Typography sx={{ mb: 2, overflowWrap: 'anywhere' }}>
            Review {reviewId} · Payment {paymentId} · {formatMoney(amount)}
          </Typography>
          <Typography id="review-decision-description" sx={{ mb: 2 }}>
            This decision is irreversible.{' '}
            {action === 'approve'
              ? 'Approval records permission to attempt posting. It does not confirm financial completion; fresh funds and eligibility checks still apply.'
              : 'Rejection records a terminal rejected payment without financial posting.'}{' '}
            Do not include credentials or unnecessary personal data.
          </Typography>
          <TextField
            autoFocus
            fullWidth
            multiline
            minRows={4}
            label="Decision justification"
            {...justificationField}
            inputRef={ref}
            slotProps={{ formHelperText: { 'aria-live': 'polite' } }}
            disabled={working}
            error={!!errors.justification}
            helperText={
              errors.justification?.message ??
              'Required; at most 2,000 characters after outer whitespace is removed.'
            }
          />
        </DialogContent>
        <DialogActions>
          <Button disabled={working} onClick={onCancel}>
            Cancel
          </Button>
          <Button
            variant="contained"
            color={action === 'reject' ? 'error' : 'primary'}
            disabled={working}
            type="submit"
          >
            {working
              ? 'Saving decision…'
              : action === 'approve'
                ? 'Confirm approval'
                : 'Confirm rejection'}
          </Button>
        </DialogActions>
      </form>
    </Dialog>
  )
}
