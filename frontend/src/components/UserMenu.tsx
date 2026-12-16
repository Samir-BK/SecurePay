import { useState } from 'react'
import Button from '@mui/material/Button'
import Popover from '@mui/material/Popover'
import MenuList from '@mui/material/MenuList'
import MenuItem from '@mui/material/MenuItem'
import Typography from '@mui/material/Typography'
import Box from '@mui/material/Box'
import { useAuth } from '@/hooks/useAuth'
export function UserMenu() {
  const { user, logout } = useAuth()
  const [anchor, setAnchor] = useState<HTMLElement | null>(null)
  return (
    <>
      <Button
        id="profile-button"
        onClick={(e) => setAnchor(e.currentTarget)}
        aria-haspopup="dialog"
        aria-expanded={!!anchor}
        aria-controls={anchor ? 'user-menu' : undefined}
      >
        My profile
      </Button>
      <Popover
        id="user-menu"
        anchorEl={anchor}
        open={!!anchor}
        onClose={() => setAnchor(null)}
        slotProps={{
          paper: {
            role: 'dialog',
            'aria-modal': true,
            'aria-labelledby': 'profile-button',
            sx: { maxWidth: 'calc(100vw - 32px)' },
          },
        }}
      >
        <Box sx={{ px: 2, py: 1, maxWidth: 280, overflowWrap: 'anywhere' }}>
          <Typography>
            {user?.firstName} {user?.lastName}
          </Typography>
          <Typography variant="body2">{user?.email}</Typography>
          <Typography variant="caption">
            {user?.role === 'ADMIN' ? 'Administrator' : 'Customer'}
          </Typography>
        </Box>
        <MenuList
          autoFocusItem
          aria-label="Profile actions"
          onKeyDown={(event) => {
            if (event.key === 'Tab') {
              event.preventDefault()
              setAnchor(null)
            }
          }}
        >
          <MenuItem
            onClick={() => {
              setAnchor(null)
              logout()
            }}
          >
            Sign out
          </MenuItem>
        </MenuList>
      </Popover>
    </>
  )
}
