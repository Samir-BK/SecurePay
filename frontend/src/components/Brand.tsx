import Box from '@mui/material/Box'
import Link from '@mui/material/Link'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import { Link as RouterLink } from 'react-router-dom'
import mark from '@/assets/securepay.svg'

interface BrandProps {
  tone?: 'light' | 'dark'
  to?: string
}

export function Brand({ tone = 'dark', to = '/dashboard' }: BrandProps) {
  return (
    <Link
      component={RouterLink}
      to={to}
      aria-label="SecurePay home"
      underline="none"
      sx={{
        color: tone === 'light' ? '#fff' : 'primary.dark',
        display: 'inline-flex',
        borderRadius: 1,
        minHeight: 44,
        alignItems: 'center',
      }}
    >
      <Stack direction="row" spacing={1.5} sx={{ alignItems: 'center' }}>
        <Box component="img" src={mark} alt="" width={34} height={34} />
        <Typography
          component="span"
          variant="h6"
          sx={{ fontSize: '1.2rem', fontWeight: 750, letterSpacing: '-0.03em' }}
        >
          SecurePay
        </Typography>
      </Stack>
    </Link>
  )
}
