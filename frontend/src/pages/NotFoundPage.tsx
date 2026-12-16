import Button from '@mui/material/Button'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import { Link } from 'react-router-dom'
import { PageHeader } from '@/components/PageHeader'
import { usePageTitle } from '@/hooks/usePageTitle'

export function NotFoundPage({ home = '/dashboard' }: { home?: string }) {
  usePageTitle('Page not found')
  return (
    <>
      <PageHeader
        title="Page not found"
        description="We couldn't find the page you're looking for."
      />
      <Stack spacing={2} sx={{ alignItems: 'flex-start' }}>
        <Typography color="text.secondary">
          Check the address or return to your workspace.
        </Typography>
        <Button component={Link} to={home} variant="contained">
          Return home
        </Button>
      </Stack>
    </>
  )
}
