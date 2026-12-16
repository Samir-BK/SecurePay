import { useState } from 'react'
import Button from '@mui/material/Button'
import Menu from '@mui/material/Menu'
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
        onClick={(e) => setAnchor(e.currentTarget)}
        aria-haspopup="menu"
        aria-expanded={!!anchor}
        aria-controls={anchor ? 'user-menu' : undefined}
      >
        My profile
      </Button>
      <Menu id="user-menu" anchorEl={anchor} open={!!anchor} onClose={() => setAnchor(null)}>
        <Box sx={{ px: 2, py: 1, maxWidth: 280, overflowWrap: 'anywhere' }}>
          <Typography>
            {user?.firstName} {user?.lastName}
          </Typography>
          <Typography variant="body2">{user?.email}</Typography>
          <Typography variant="caption">
            {user?.role === 'ADMIN' ? 'Administrator' : 'Customer'}
          </Typography>
        </Box>
        <MenuItem
          onClick={() => {
            setAnchor(null)
            logout()
          }}
        >
          Sign out
        </MenuItem>
      </Menu>
    </>
  )
}
