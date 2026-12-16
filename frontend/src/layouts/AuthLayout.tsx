import Box from '@mui/material/Box'
import Link from '@mui/material/Link'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import useMediaQuery from '@mui/material/useMediaQuery'
import { useTheme } from '@mui/material/styles'
import { Link as RouterLink, NavLink } from 'react-router-dom'
import { Brand } from '@/components/Brand'
import { RouteContent } from '@/components/RouteContent'
import { SkipLink } from '@/components/SkipLink'

export function AuthLayout() {
  const wide = useMediaQuery(useTheme().breakpoints.up('lg'))
  return (
    <Box
      sx={{
        minHeight: '100dvh',
        display: 'grid',
        gridTemplateColumns: wide ? '0.85fr 1.15fr' : '1fr',
      }}
    >
      <SkipLink />
      {wide && (
        <Box
          component="aside"
          aria-label="SecurePay introduction"
          sx={{
            bgcolor: 'primary.dark',
            color: '#fff',
            p: 6,
            display: 'flex',
            flexDirection: 'column',
          }}
        >
          <Brand tone="light" />
          <Box sx={{ my: 'auto', py: 8, maxWidth: 400 }}>
            <Typography variant="overline" sx={{ color: '#9dc3f6' }}>
              A clearer perspective
            </Typography>
            <Typography
              component="p"
              sx={{
                fontSize: 'clamp(2rem, 3.5vw, 3.2rem)',
                fontWeight: 750,
                lineHeight: 1.15,
                letterSpacing: '-0.04em',
                mt: 2,
              }}
            >
              Clarity for every transaction.
            </Typography>
            <Typography sx={{ mt: 3, color: '#c4d2e7' }}>
              One place for your financial workspace.
            </Typography>
          </Box>
          <Typography variant="caption" sx={{ color: '#b6c8e2' }}>
            SecurePay · Banking workspace
          </Typography>
        </Box>
      )}
      <Box sx={{ p: { xs: 3, sm: 5 }, display: 'flex', flexDirection: 'column', minWidth: 0 }}>
        <Stack
          component="header"
          direction={{ xs: 'column', sm: 'row' }}
          sx={{
            justifyContent: 'space-between',
            alignItems: { xs: 'flex-start', sm: 'center' },
            gap: 2,
            mb: 5,
          }}
        >
          {!wide && <Brand />}
          <Link
            component={RouterLink}
            to="/dashboard"
            sx={{ ml: { xs: 0, sm: 'auto' }, fontSize: '0.875rem' }}
          >
            Go to workspace
          </Link>
        </Stack>
        <Box
          component="main"
          id="main-content"
          tabIndex={-1}
          aria-labelledby="page-title"
          sx={{ width: '100%', maxWidth: 480, mx: 'auto', my: 'auto', py: 3 }}
        >
          <Stack
            component="nav"
            aria-label="Authentication navigation"
            direction="row"
            spacing={3}
            sx={{ mb: 4 }}
          >
            <Link
              component={NavLink}
              to="/auth/login"
              sx={{ py: 1, '&.active': { fontWeight: 750, borderBottom: '2px solid' } }}
            >
              Sign in
            </Link>
            <Link
              component={NavLink}
              to="/auth/register"
              sx={{ py: 1, '&.active': { fontWeight: 750, borderBottom: '2px solid' } }}
            >
              Create account
            </Link>
          </Stack>
          <RouteContent />
        </Box>
      </Box>
    </Box>
  )
}
