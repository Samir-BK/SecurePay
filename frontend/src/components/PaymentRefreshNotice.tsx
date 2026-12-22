import Alert from '@mui/material/Alert'
export function PaymentRefreshNotice({ paused }: { paused: boolean }) {
  return paused ? (
    <Alert severity="info" sx={{ my: 2 }}>
      Automatic status refresh is paused. Use the manual status or refresh button to check again. A
      pending payment is not a failed payment; do not send a replacement.
    </Alert>
  ) : null
}
