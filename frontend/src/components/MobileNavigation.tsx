import { useState } from 'react'
import Drawer from '@mui/material/Drawer'
import IconButton from '@mui/material/IconButton'
import MenuIcon from '@mui/icons-material/Menu'
import Box from '@mui/material/Box'
import { WorkspaceNavigation } from '@/components/WorkspaceNavigation'
import type { WorkspaceKind } from '@/types/ui'

export function MobileNavigation({ kind }: { kind: WorkspaceKind }) {
  const [open, setOpen] = useState(false)
  const close = () => {
    setOpen(false)
  }
  return (
    <>
      <IconButton
        aria-label="Open navigation"
        aria-expanded={open}
        aria-controls={open ? 'mobile-navigation' : undefined}
        onClick={() => {
          setOpen(true)
        }}
      >
        <MenuIcon />
      </IconButton>
      <Drawer
        open={open}
        onClose={close}
        variant="temporary"
        slotProps={{
          paper: {
            id: 'mobile-navigation',
            role: 'dialog',
            'aria-modal': true,
            'aria-label': `${kind === 'admin' ? 'Admin' : 'Customer'} navigation`,
            sx: { width: 'min(84vw, 280px)', bgcolor: 'primary.dark', color: '#fff' },
          },
        }}
      >
        <Box sx={{ height: '100%' }}>
          <WorkspaceNavigation kind={kind} onClose={close} onNavigate={close} />
        </Box>
      </Drawer>
    </>
  )
}
