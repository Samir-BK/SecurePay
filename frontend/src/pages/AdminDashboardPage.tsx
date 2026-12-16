import { z } from 'zod'
import Alert from '@mui/material/Alert'
import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import TextField from '@mui/material/TextField'
import Typography from '@mui/material/Typography'
import { Link, useNavigate } from 'react-router-dom'
import { PageHeader } from '@/components/PageHeader'
import { LoadingState } from '@/components/LoadingState'
import { AdminRequestError } from '@/components/AdminRequestError'
import { FundingRecoveryNotice } from '@/components/FundingRecoveryNotice'
import { useAdminStatus } from '@/hooks/useAdmin'
import { useAuth } from '@/hooks/useAuth'
import { usePageTitle } from '@/hooks/usePageTitle'
import { useZodForm } from '@/hooks/useZodForm'
import { accountIdSchema } from '@/schemas/account'
const lookupSchema = z.object({ id: accountIdSchema })
export function AdminDashboardPage() {
  usePageTitle('Admin dashboard')
  const query = useAdminStatus()
  const { user } = useAuth()
  const navigate = useNavigate()
  const form = useZodForm<{ id: string }>(lookupSchema, { defaultValues: { id: '' } })
  const { ref, ...field } = form.register('id')
  const lookup = form.handleSubmit((value) => {
    void navigate(`/admin/payments/${value.id}`)
  })
  return (
    <>
      <PageHeader
        title="Admin dashboard"
        description={`Welcome, ${user?.firstName ?? ''} ${user?.lastName ?? ''}.`}
        action={
          <Button
            disabled={query.isFetching}
            onClick={() => {
              void query.refetch()
            }}
          >
            Refresh administrator access
          </Button>
        }
      />
      <Typography sx={{ mb: 3, overflowWrap: 'anywhere' }}>{user?.email}</Typography>
      <FundingRecoveryNotice />
      {query.isPending ? (
        <LoadingState label="Checking administrator access…" />
      ) : query.isError ? (
        <AdminRequestError
          error={query.error}
          onRetry={() => {
            void query.refetch()
          }}
        />
      ) : (
        <>
          <Alert severity="success">
            Administrator access granted. The status endpoint returned {query.data.status}.
          </Alert>
          <Typography color="text.secondary" sx={{ my: 3 }}>
            This verifies access to the administrator endpoint. Platform-wide statistics are not
            provided.
          </Typography>
          <Paper variant="outlined" sx={{ p: 3, mb: 3 }}>
            <Typography component="h2" variant="h3">
              Simulated money only
            </Typography>
            <Typography sx={{ my: 2 }}>
              Funding creates simulated EUR ledger money. It does not collect a real bank deposit or
              move external funds.
            </Typography>
            <Button component={Link} to="/admin/funding" variant="contained">
              Open simulated funding
            </Button>
          </Paper>
          <Paper
            component="form"
            aria-label="Inspect administrator payment"
            variant="outlined"
            noValidate
            onSubmit={(event) => {
              void lookup(event)
            }}
            sx={{ p: 3 }}
          >
            <Typography component="h2" variant="h3" sx={{ mb: 3 }}>
              Inspect a payment
            </Typography>
            <Stack spacing={2}>
              <TextField
                label="Payment ID"
                {...field}
                inputRef={ref}
                required
                error={!!form.formState.errors.id}
                helperText={
                  form.formState.errors.id?.message ??
                  'Enter a known payment UUID. There is no administrator payment search endpoint.'
                }
              />
              <Button type="submit" variant="outlined">
                Inspect payment
              </Button>
            </Stack>
          </Paper>
        </>
      )}
    </>
  )
}
