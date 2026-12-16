import CircularProgress from '@mui/material/CircularProgress'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'

export function LoadingState({ label = 'Loading page…' }: { label?: string }) {
  return (
    <Stack
      role="status"
      aria-live="polite"
      spacing={2}
      sx={{ alignItems: 'center', justifyContent: 'center', minHeight: 220, p: 4 }}
    >
      <CircularProgress size={28} aria-hidden="true" />
      <Typography variant="body2" color="text.secondary">
        {label}
      </Typography>
    </Stack>
  )
}
