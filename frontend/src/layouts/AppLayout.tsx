import { Suspense } from 'react'
import Typography from '@mui/material/Typography'
import AppBar from '@mui/material/AppBar'
import Container from '@mui/material/Container'
import Toolbar from '@mui/material/Toolbar'
import { Outlet } from 'react-router-dom'
import { Brand } from '@/components/Brand'

export function AppLayout() {
  return (
    <>
      <AppBar
        position="static"
        color="inherit"
        elevation={0}
        sx={{ borderBottom: 1, borderColor: 'divider' }}
      >
        <Toolbar>
          <Brand />
        </Toolbar>
      </AppBar>
      <Container component="main" maxWidth="md" sx={{ py: { xs: 5, md: 10 } }}>
        <Suspense fallback={<Typography role="status">Loading…</Typography>}>
          <Outlet />
        </Suspense>
      </Container>
    </>
  )
}
