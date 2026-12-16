import AppBar from '@mui/material/AppBar'
import Box from '@mui/material/Box'
import Button from '@mui/material/Button'
import Container from '@mui/material/Container'
import Drawer from '@mui/material/Drawer'
import Toolbar from '@mui/material/Toolbar'
import Typography from '@mui/material/Typography'
import useMediaQuery from '@mui/material/useMediaQuery'
import { useTheme } from '@mui/material/styles'
import { Link } from 'react-router-dom'
import { MobileNavigation } from '@/components/MobileNavigation'
import { RouteContent } from '@/components/RouteContent'
import { SkipLink } from '@/components/SkipLink'
import { StatusChip } from '@/components/StatusChip'
import { WorkspaceNavigation } from '@/components/WorkspaceNavigation'
import type { WorkspaceKind } from '@/types/ui'

export function WorkspaceLayout({ kind }: { kind: WorkspaceKind }) {
  const theme = useTheme()
  const desktop = useMediaQuery(theme.breakpoints.up('md'))
  const label = kind === 'admin' ? 'Admin' : 'Customer'
  return (
    <Box sx={{ display: 'flex', minHeight: '100dvh' }}>
      <SkipLink />
      {desktop && (
        <Drawer
          variant="permanent"
          open
          sx={{ width: 264, flexShrink: 0 }}
          slotProps={{
            paper: {
              sx: {
                width: 264,
                boxSizing: 'border-box',
                bgcolor: 'primary.dark',
                color: '#fff',
                borderRight: 0,
              },
            },
          }}
        >
          <Box component="aside" aria-label={`${label} navigation`} sx={{ height: '100%' }}>
            <WorkspaceNavigation kind={kind} />
          </Box>
        </Drawer>
      )}
      <Box sx={{ flex: 1, minWidth: 0 }}>
        <AppBar position="sticky">
          <Toolbar sx={{ gap: 1.5 }}>
            {!desktop && <MobileNavigation kind={kind} />}
            <Typography component="p" variant="h6" noWrap sx={{ flex: 1, minWidth: 0 }}>
              {label} workspace
            </Typography>
            <Box sx={{ display: { xs: 'none', sm: 'block' } }}>
              <StatusChip status="PREVIEW" />
            </Box>
            <Button component={Link} to="/auth/login" variant="outlined" size="small">
              Sign in
            </Button>
          </Toolbar>
        </AppBar>
        <Container
          component="main"
          id="main-content"
          tabIndex={-1}
          aria-labelledby="page-title"
          maxWidth="lg"
          sx={{ py: { xs: 3, md: 5 }, px: { xs: 2, sm: 3, md: 5 } }}
        >
          <RouteContent />
        </Container>
      </Box>
    </Box>
  )
}
