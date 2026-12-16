import Alert from '@mui/material/Alert'
import AlertTitle from '@mui/material/AlertTitle'
import Button from '@mui/material/Button'
import Typography from '@mui/material/Typography'

interface ErrorStateProps {
  title?: string
  description?: string
  onRetry?: () => void
}

export function ErrorState({
  title = 'Something went wrong',
  description = 'Please try again.',
  onRetry,
}: ErrorStateProps) {
  return (
    <Alert severity="error" variant="outlined" role="alert" aria-label={title}>
      <AlertTitle>{title}</AlertTitle>
      <Typography variant="body2">{description}</Typography>
      {onRetry && (
        <Button onClick={onRetry} color="error" sx={{ mt: 2 }}>
          Try again
        </Button>
      )}
    </Alert>
  )
}
