import { Link } from 'react-router-dom'
import { useController } from 'react-hook-form'
import { useEffect, useRef, useState } from 'react'
import Alert from '@mui/material/Alert'
import Box from '@mui/material/Box'
import Button from '@mui/material/Button'
import MenuItem from '@mui/material/MenuItem'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import Stepper from '@mui/material/Stepper'
import Step from '@mui/material/Step'
import StepLabel from '@mui/material/StepLabel'
import TextField from '@mui/material/TextField'
import Typography from '@mui/material/Typography'
import { PageHeader } from '@/components/PageHeader'
import { LoadingState } from '@/components/LoadingState'
import { AccountError } from '@/components/AccountError'
import { EmptyState } from '@/components/EmptyState'
import { PaymentProgress } from '@/components/PaymentProgress'
import { PaymentRefreshNotice } from '@/components/PaymentRefreshNotice'
import { paymentLifecycle } from '@/schemas/payment'
import { useBoundedPaymentRefresh } from '@/hooks/useBoundedPaymentRefresh'
import { StatusChip } from '@/components/StatusChip'
import { useAccounts } from '@/hooks/useAccounts'
import { useTransfer } from '@/hooks/useTransfer'
import { usePageTitle } from '@/hooks/usePageTitle'
import { useZodForm } from '@/hooks/useZodForm'
import { transferSchema } from '@/schemas/transfer'
import type { TransferDetails, TransferPayload } from '@/schemas/transfer'
import { decimalMoney, formatMoney, parseBalance } from '@/utils/money'
import { rejectionMessage } from '@/utils/transfer-errors'
export function TransferPage() {
  usePageTitle('Transfers')
  const query = useAccounts()
  const transfer = useTransfer()
  const [review, setReview] = useState<TransferPayload | null>(null)
  const form = useZodForm<TransferDetails>(transferSchema, {
    defaultValues: { sourceAccountId: '', destinationAccountId: '', amount: '' },
  })
  const { field: sourceField } = useController({ name: 'sourceAccountId', control: form.control })
  const submit = form.handleSubmit((values) => {
    const source = query.data?.find((a) => a.id === values.sourceAccountId)
    if (!source || source.status !== 'ACTIVE') {
      form.setError('sourceAccountId', { message: 'Choose an active source account' })
      return
    }
    const amount = parseBalance(values.amount)
    if (amount > source.balance) {
      form.setError('amount', { message: 'Amount exceeds the current source balance' })
      return
    }
    setReview(
      Object.freeze({
        sourceAccountId: values.sourceAccountId,
        destinationAccountId: values.destinationAccountId,
        amount: decimalMoney(amount),
      }),
    )
  })
  const bind = (field: keyof TransferDetails) => {
    const { ref, ...props } = form.register(field)
    return { ...props, inputRef: ref }
  }
  const intent = transfer.intent
  const refresh = useBoundedPaymentRefresh(
    `transfer:${intent?.paymentId ?? ''}`,
    intent?.phase === 'pending' && intent.payment?.status === 'PENDING',
    transfer.working,
    false,
    transfer.check,
  )
  const source = query.data?.find(
    (a) => a.id === (intent?.payload.sourceAccountId ?? review?.sourceAccountId),
  )
  const activeStep = intent ? 2 : review ? 1 : 0
  const stepHeading = useRef<HTMLHeadingElement>(null)
  const previousStep = useRef(activeStep)
  useEffect(() => {
    if (activeStep > 0) stepHeading.current?.focus()
    else if (previousStep.current > 0) {
      const pageHeading = document.getElementById('page-title')
      if (pageHeading) {
        pageHeading.tabIndex = -1
        pageHeading.focus()
      }
    }
    previousStep.current = activeStep
  }, [activeStep])
  return (
    <>
      <PageHeader title="Transfers" description="Send EUR between customer accounts." />
      <Stepper activeStep={activeStep} alternativeLabel sx={{ mb: 4 }}>
        {['Details', 'Review and confirm', 'Payment result'].map((label, index) => (
          <Step key={label}>
            <StepLabel aria-current={index === activeStep ? 'step' : undefined}>{label}</StepLabel>
          </Step>
        ))}
      </Stepper>
      {transfer.blockedByRecovery ? (
        <Alert severity="warning">
          An earlier transfer is unresolved and recovery details are unavailable in this session.
          Sign in as the original sender in this tab if possible. Do not send a replacement; ask
          your administrator to verify the previous outcome.
        </Alert>
      ) : intent ? (
        <Paper variant="outlined" sx={{ p: 3 }}>
          <Typography component="h2" variant="h3" ref={stepHeading} tabIndex={-1} sx={{ mb: 2 }}>
            Payment result
          </Typography>
          {intent.payment && (
            <>
              <StatusChip status={paymentLifecycle(intent.payment)} />
              <PaymentProgress payment={intent.payment} />
            </>
          )}
          <PaymentRefreshNotice paused={refresh.paused} />
          <Typography sx={{ my: 2, overflowWrap: 'anywhere' }}>
            Amount: {formatMoney(parseBalance(intent.payload.amount))}
          </Typography>
          <Typography sx={{ overflowWrap: 'anywhere' }}>
            Source account ID: {intent.payload.sourceAccountId}
          </Typography>
          <Typography sx={{ overflowWrap: 'anywhere' }}>
            Recipient account ID: {intent.payload.destinationAccountId}
          </Typography>
          {intent.paymentId && (
            <Typography sx={{ my: 2, overflowWrap: 'anywhere' }}>
              Payment ID: {intent.paymentId}
            </Typography>
          )}
          {intent.phase === 'completed' ? (
            <Alert severity="success">
              Transfer completed.
              {intent.replayed
                ? ' The original payment was returned; no duplicate transfer was created.'
                : ''}
            </Alert>
          ) : intent.phase === 'rejected' ? (
            <Alert severity="error">
              Transfer rejected. {rejectionMessage(intent.payment?.failureCode ?? null)}
            </Alert>
          ) : intent.phase === 'pending' ? (
            <Alert severity="info">
              {intent.payment && paymentLifecycle(intent.payment) === 'UNDER_REVIEW'
                ? 'The payment is under review. Approval does not guarantee completion.'
                : 'The payment is pending. It has not been confirmed as completed.'}{' '}
              Keep the original request and check its status.
            </Alert>
          ) : intent.phase === 'submitting' ? (
            <LoadingState label="Submitting the confirmed transfer…" />
          ) : (
            <Alert severity="warning">{intent.message}</Alert>
          )}
          <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} sx={{ mt: 3 }}>
            {intent.paymentId && !['completed', 'rejected'].includes(intent.phase) && (
              <Button
                disabled={transfer.working}
                onClick={() => {
                  void transfer.check()
                }}
              >
                Check payment status
              </Button>
            )}
            {['pending', 'uncertain'].includes(intent.phase) && (
              <Button
                disabled={transfer.working}
                variant="outlined"
                onClick={() => {
                  void transfer.retry()
                }}
              >
                Retry original transfer
              </Button>
            )}
            {['completed', 'rejected'].includes(intent.phase) && (
              <Button
                disabled={transfer.working}
                onClick={() => {
                  transfer.startNew()
                  setReview(null)
                  form.reset()
                }}
              >
                Start a new transfer
              </Button>
            )}
          </Stack>
        </Paper>
      ) : review ? (
        <Paper variant="outlined" sx={{ p: 3 }}>
          <Typography component="h2" variant="h3" ref={stepHeading} tabIndex={-1}>
            Review transfer
          </Typography>
          <Typography sx={{ mt: 2, overflowWrap: 'anywhere' }}>
            From: {source?.accountNumber ?? review.sourceAccountId}
          </Typography>
          <Typography sx={{ mt: 2, overflowWrap: 'anywhere' }}>
            Recipient account ID: {review.destinationAccountId}
          </Typography>
          <Typography sx={{ my: 2 }}>Amount: {formatMoney(parseBalance(review.amount))}</Typography>
          <Alert severity="info">
            Confirm the recipient account ID carefully. The backend checks eligibility and available
            funds when processing.
          </Alert>
          <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} sx={{ mt: 3 }}>
            <Button onClick={() => setReview(null)}>Edit details</Button>
            <Button
              variant="contained"
              onClick={() => {
                void transfer.confirm(review)
              }}
            >
              Confirm transfer
            </Button>
          </Stack>
        </Paper>
      ) : query.isPending ? (
        <LoadingState label="Loading source accounts…" />
      ) : query.isError ? (
        <AccountError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : query.data.filter((a) => a.status === 'ACTIVE').length === 0 ? (
        <EmptyState
          title="No active source accounts"
          description="An active EUR account is required to send a transfer."
        />
      ) : (
        <Paper variant="outlined" sx={{ p: 3 }}>
          <Box
            component="form"
            aria-label="Transfer details"
            noValidate
            onSubmit={(e) => {
              void submit(e)
            }}
          >
            <Stack spacing={3}>
              <TextField
                select
                label="Source account"
                value={sourceField.value}
                onChange={sourceField.onChange}
                onBlur={sourceField.onBlur}
                inputRef={sourceField.ref}
                required
                error={!!form.formState.errors.sourceAccountId}
                helperText={form.formState.errors.sourceAccountId?.message}
              >
                {query.data
                  .filter((a) => a.status === 'ACTIVE')
                  .map((a) => (
                    <MenuItem key={a.id} value={a.id}>
                      {a.accountNumber} · {formatMoney(a.balance)}
                    </MenuItem>
                  ))}
              </TextField>
              <TextField
                label="Recipient account ID"
                {...bind('destinationAccountId')}
                required
                error={!!form.formState.errors.destinationAccountId}
                helperText={
                  form.formState.errors.destinationAccountId?.message ??
                  'Ask the recipient for their account UUID, not their 20-digit account number. Recipient existence is verified by the backend on submission.'
                }
              />
              <TextField
                label="Amount (EUR)"
                {...bind('amount')}
                required
                slotProps={{ htmlInput: { inputMode: 'decimal' } }}
                error={!!form.formState.errors.amount}
                helperText={
                  form.formState.errors.amount?.message ??
                  'Use a decimal point and at most two decimal places.'
                }
              />
              <Button type="submit" variant="contained">
                Review transfer
              </Button>
            </Stack>
          </Box>
        </Paper>
      )}
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} sx={{ mt: 3 }}>
        <Button component={Link} to="/payments">
          View payment history
        </Button>
        {intent?.paymentId && (
          <Button component={Link} to={`/payments/${intent.paymentId}`}>
            View payment details
          </Button>
        )}
      </Stack>
      <Alert severity="info" sx={{ mt: 2 }}>
        For an uncertain transfer, compare the payment ID, source, recipient, amount and time in
        history. A similar record or an empty page does not settle the outcome. Return here for the
        original request's status check; viewing history never clears recovery warnings.
      </Alert>
      <Alert severity="warning" sx={{ mt: 3 }}>
        Keep this tab open until the outcome is confirmed. Reloading loses the original request
        details. After an uncertain response or session loss, recover the original transfer here; do
        not create a replacement payment.
      </Alert>
    </>
  )
}
