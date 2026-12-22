import Alert from '@mui/material/Alert'
import Box from '@mui/material/Box'
import Typography from '@mui/material/Typography'
import { StatusChip } from '@/components/StatusChip'
import { PaymentProgress } from '@/components/PaymentProgress'
import { paymentLifecycle } from '@/schemas/payment'
import type { Payment } from '@/schemas/payment'
import { formatMoney } from '@/utils/money'
import { rejectionMessage } from '@/utils/transfer-errors'
import { paymentType } from '@/utils/payment-labels'
export function PaymentSummary({
  payment,
  showProgress = false,
}: {
  payment: Payment
  showProgress?: boolean
}) {
  return (
    <Box sx={{ overflowWrap: 'anywhere' }}>
      <Typography variant="h3" component="p" sx={{ mb: 2 }}>
        {paymentType(payment.type)} · {formatMoney(payment.amount)}
      </Typography>
      <StatusChip status={paymentLifecycle(payment)} />
      {showProgress && <PaymentProgress payment={payment} />}
      <Typography
        component="dl"
        sx={{ m: 0, '& dt': { color: 'text.secondary', mt: 2 }, '& dd': { m: 0, mt: 0.5 } }}
      >
        <dt>Payment ID</dt>
        <dd>{payment.id}</dd>
        <dt>Source account ID</dt>
        <dd>{payment.sourceAccountId ?? 'Simulated funding source'}</dd>
        <dt>Recipient account ID</dt>
        <dd>{payment.destinationAccountId}</dd>
        <dt>Currency</dt>
        <dd>{payment.currency}</dd>
        <dt>Created</dt>
        <dd>
          <time dateTime={payment.createdAt}>
            {new Date(payment.createdAt).toLocaleString('en-IE')}
          </time>
        </dd>
        {payment.completedAt && (
          <>
            <dt>Completed</dt>
            <dd>
              <time dateTime={payment.completedAt}>
                {new Date(payment.completedAt).toLocaleString('en-IE')}
              </time>
            </dd>
          </>
        )}
      </Typography>
      {payment.status === 'REJECTED' ? (
        <Alert severity="error" sx={{ mt: 2 }}>
          Rejected payment. {rejectionMessage(payment.failureCode)} No completed financial
          transaction was posted for this payment.
        </Alert>
      ) : payment.status === 'PENDING' ? (
        <Alert severity="info" sx={{ mt: 2 }}>
          {paymentLifecycle(payment) === 'UNDER_REVIEW'
            ? 'This payment is under review. Approval and completion are not guaranteed.'
            : 'Pending lifecycle record. A completed financial transaction has not been confirmed.'}
        </Alert>
      ) : (
        <Typography color="text.secondary" sx={{ mt: 2 }}>
          Completed payment. Its financial postings appear in the relevant account transaction
          history.
        </Typography>
      )}
    </Box>
  )
}
