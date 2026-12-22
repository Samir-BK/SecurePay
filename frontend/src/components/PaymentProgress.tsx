import Box from '@mui/material/Box'
import Stepper from '@mui/material/Stepper'
import Step from '@mui/material/Step'
import StepLabel from '@mui/material/StepLabel'
import Typography from '@mui/material/Typography'
import { paymentLifecycle } from '@/schemas/payment'
import type { Payment } from '@/schemas/payment'
export function PaymentProgress({ payment }: { payment: Payment }) {
  const lifecycle = paymentLifecycle(payment)
  const terminal = payment.status !== 'PENDING'
  const unsuccessful = payment.status === 'REJECTED'
  return (
    <Box role="status" aria-label="Payment progress" sx={{ my: 2 }}>
      <Typography sx={{ mb: 2 }}>
        {lifecycle === 'UNDER_REVIEW'
          ? 'Under review. No completed financial transaction is confirmed.'
          : lifecycle === 'PROCESSING'
            ? 'Processing. Completion is not yet confirmed.'
            : unsuccessful
              ? 'Unsuccessful. No completed posting exists for this payment.'
              : 'Completed. Financial posting is confirmed.'}
      </Typography>
      <Stepper activeStep={terminal ? 2 : 1} alternativeLabel>
        {[
          'Accepted',
          lifecycle === 'UNDER_REVIEW' ? 'Under review' : 'Processing',
          unsuccessful ? 'Unsuccessful' : 'Completed',
        ].map((label, index) => (
          <Step
            key={label}
            completed={index === 0 || (!unsuccessful && payment.status === 'COMPLETED')}
          >
            <StepLabel
              error={unsuccessful && index === 2}
              aria-current={index === (terminal ? 2 : 1) ? 'step' : undefined}
            >
              {label}
            </StepLabel>
          </Step>
        ))}
      </Stepper>
    </Box>
  )
}
