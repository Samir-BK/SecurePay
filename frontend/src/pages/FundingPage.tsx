import { useEffect, useRef, useState } from 'react'
import Alert from '@mui/material/Alert'
import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import Stepper from '@mui/material/Stepper'
import Step from '@mui/material/Step'
import StepLabel from '@mui/material/StepLabel'
import TextField from '@mui/material/TextField'
import Typography from '@mui/material/Typography'
import { Link } from 'react-router-dom'
import { PageHeader } from '@/components/PageHeader'
import { LoadingState } from '@/components/LoadingState'
import { PaymentSummary } from '@/components/PaymentSummary'
import { useFunding } from '@/hooks/useFunding'
import { usePageTitle } from '@/hooks/usePageTitle'
import { useZodForm } from '@/hooks/useZodForm'
import { fundingSchema } from '@/schemas/funding'
import type { FundingDetails, FundingPayload } from '@/schemas/funding'
import { decimalMoney, formatMoney, parseBalance } from '@/utils/money'
export function FundingPage() {
  usePageTitle('Funding')
  const funding = useFunding()
  const [review, setReview] = useState<FundingPayload | null>(null)
  const form = useZodForm<FundingDetails>(fundingSchema, {
    defaultValues: { destinationAccountId: '', amount: '' },
  })
  const submit = form.handleSubmit((value) =>
    setReview(
      Object.freeze({
        destinationAccountId: value.destinationAccountId,
        amount: decimalMoney(parseBalance(value.amount)),
      }),
    ),
  )
  const bind = (name: keyof FundingDetails) => {
    const { ref, ...field } = form.register(name)
    return { ...field, inputRef: ref }
  }
  const intent = funding.intent
  const step = intent ? 2 : review ? 1 : 0
  const heading = useRef<HTMLHeadingElement>(null)
  const previousStep = useRef(step)
  useEffect(() => {
    if (step > 0) heading.current?.focus()
    else if (previousStep.current > 0) {
      const pageHeading = document.getElementById('page-title')
      if (pageHeading) {
        pageHeading.tabIndex = -1
        pageHeading.focus()
      }
    }
    previousStep.current = step
  }, [step])
  return (
    <>
      <PageHeader title="Funding" description="Administrator-only simulated EUR funding." />
      <Alert severity="warning" sx={{ mb: 3 }}>
        Simulation only: this creates test ledger money. No real bank deposit or external payment
        occurs.
      </Alert>
      <Stepper activeStep={step} alternativeLabel sx={{ mb: 4 }}>
        {['Details', 'Review and confirm', 'Funding result'].map((label, index) => (
          <Step key={label}>
            <StepLabel aria-current={index === step ? 'step' : undefined}>{label}</StepLabel>
          </Step>
        ))}
      </Stepper>
      {funding.blockedByRecovery ? (
        <Alert severity="warning">
          Earlier simulated funding is unresolved and recovery details are unavailable in this
          session. Sign in as the original administrator in this tab if possible. Do not issue
          replacement funding; independently verify the previous payment outcome.
        </Alert>
      ) : intent ? (
        <Paper variant="outlined" sx={{ p: 3 }}>
          <Typography component="h2" variant="h3" ref={heading} tabIndex={-1} sx={{ mb: 3 }}>
            Funding result
          </Typography>
          {intent.payment ? (
            <PaymentSummary payment={intent.payment} />
          ) : (
            <>
              <Typography sx={{ overflowWrap: 'anywhere' }}>
                Destination account ID: {intent.payload.destinationAccountId}
              </Typography>
              <Typography sx={{ my: 2 }}>
                Simulated amount: {formatMoney(parseBalance(intent.payload.amount))}
              </Typography>
            </>
          )}
          {intent.paymentId && !intent.payment && (
            <Typography sx={{ overflowWrap: 'anywhere' }}>
              Payment ID: {intent.paymentId}
            </Typography>
          )}
          {intent.phase === 'submitting' ? (
            <LoadingState label="Submitting the confirmed simulated funding…" />
          ) : ['uncertain', 'conflict', 'blocked'].includes(intent.phase) ? (
            <Alert severity="warning" sx={{ mt: 3 }}>
              {intent.message}
            </Alert>
          ) : intent.replayed ? (
            <Alert severity="info" sx={{ mt: 3 }}>
              The original funding payment was returned. No duplicate funding was created.
            </Alert>
          ) : null}
          <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} sx={{ mt: 3 }}>
            {intent.paymentId && (
              <Button component={Link} to={`/admin/payments/${intent.paymentId}`}>
                View administrator payment details
              </Button>
            )}
            {intent.paymentId && !['completed', 'rejected'].includes(intent.phase) && (
              <Button
                disabled={funding.working}
                onClick={() => {
                  void funding.check()
                }}
              >
                Check funding status
              </Button>
            )}
            {['pending', 'uncertain'].includes(intent.phase) && (
              <Button
                disabled={funding.working}
                onClick={() => {
                  void funding.retry()
                }}
              >
                Retry original funding
              </Button>
            )}
            {['completed', 'rejected'].includes(intent.phase) && (
              <Button
                disabled={funding.working}
                onClick={() => {
                  funding.startNew()
                  setReview(null)
                  form.reset()
                }}
              >
                Start new simulated funding
              </Button>
            )}
          </Stack>
        </Paper>
      ) : review ? (
        <Paper variant="outlined" sx={{ p: 3 }}>
          <Typography component="h2" variant="h3" ref={heading} tabIndex={-1}>
            Review simulated funding
          </Typography>
          <Typography sx={{ mt: 3, overflowWrap: 'anywhere' }}>
            Destination account ID: {review.destinationAccountId}
          </Typography>
          <Typography sx={{ my: 2 }}>
            Simulated amount: {formatMoney(parseBalance(review.amount))}
          </Typography>
          <Alert severity="warning">
            Confirm the customer account UUID and amount. The backend checks account eligibility and
            balance overflow. This creates simulated money only.
          </Alert>
          <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} sx={{ mt: 3 }}>
            <Button onClick={() => setReview(null)}>Edit funding details</Button>
            <Button
              variant="contained"
              onClick={() => {
                void funding.confirm(review)
              }}
            >
              Confirm simulated funding
            </Button>
          </Stack>
        </Paper>
      ) : (
        <Paper
          component="form"
          aria-label="Simulated funding details"
          variant="outlined"
          noValidate
          onSubmit={(event) => {
            void submit(event)
          }}
          sx={{ p: 3 }}
        >
          <Stack spacing={3}>
            <TextField
              label="Destination customer account ID"
              {...bind('destinationAccountId')}
              required
              error={!!form.formState.errors.destinationAccountId}
              helperText={
                form.formState.errors.destinationAccountId?.message ??
                'Enter the customer account UUID, not its 20-digit number. Account existence and eligibility are verified by the backend on submission.'
              }
            />
            <TextField
              label="Simulated amount (EUR)"
              {...bind('amount')}
              required
              slotProps={{ htmlInput: { inputMode: 'decimal' } }}
              error={!!form.formState.errors.amount}
              helperText={
                form.formState.errors.amount?.message ??
                'Positive EUR amount with at most two decimal places.'
              }
            />
            <Button type="submit" variant="contained">
              Review simulated funding
            </Button>
          </Stack>
        </Paper>
      )}
      <Alert severity="warning" sx={{ mt: 3 }}>
        Keep this tab open until the outcome is confirmed. Reloading loses the original key and
        payload. After an uncertain response or session loss, recover the original funding request;
        do not generate replacement funding.
      </Alert>
    </>
  )
}
