import Box from '@mui/material/Box'
import IconButton from '@mui/material/IconButton'
import List from '@mui/material/List'
import ListItem from '@mui/material/ListItem'
import ListItemButton from '@mui/material/ListItemButton'
import ListItemIcon from '@mui/material/ListItemIcon'
import ListItemText from '@mui/material/ListItemText'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import CloseIcon from '@mui/icons-material/Close'
import { NavLink } from 'react-router-dom'
import { Brand } from '@/components/Brand'
import { navigation } from '@/config/navigation'
import type { WorkspaceKind } from '@/types/ui'

interface WorkspaceNavigationProps {
  kind: WorkspaceKind
  onNavigate?: () => void
  onClose?: () => void
}

export function WorkspaceNavigation({ kind, onNavigate, onClose }: WorkspaceNavigationProps) {
  const label = kind === 'admin' ? 'Admin' : 'Customer'
  return (
    <Box sx={{ display: 'flex', flexDirection: 'column', minHeight: '100%', p: 2.5 }}>
      <Stack direction="row" sx={{ alignItems: 'center', justifyContent: 'space-between', mb: 4 }}>
        <Brand tone="light" to={kind === 'admin' ? '/admin/dashboard' : '/dashboard'} />
        {onClose && (
          <IconButton
            autoFocus
            onClick={onClose}
            aria-label="Close navigation"
            sx={{ color: '#fff' }}
          >
            <CloseIcon />
          </IconButton>
        )}
      </Stack>
      <Typography variant="overline" sx={{ color: '#b6c8e2', px: 1.5, mb: 1.5 }}>
        {label} workspace
      </Typography>
      <Box component="nav" aria-label={`${label} primary navigation`}>
        <List disablePadding>
          {navigation[kind].map(({ path, label: text, icon: Icon }) => (
            <ListItem key={path} disablePadding>
              <ListItemButton
                component={NavLink}
                to={path}
                end={path !== '/accounts' && path !== '/payments'}
                onClick={onNavigate}
                sx={{
                  color: '#e5edf8',
                  '&:hover': { bgcolor: 'rgba(255,255,255,0.07)' },
                  '&.active': { color: '#fff' },
                }}
              >
                <ListItemIcon sx={{ color: 'inherit', minWidth: 40 }}>
                  <Icon fontSize="small" aria-hidden="true" />
                </ListItemIcon>
                <ListItemText
                  primary={text}
                  slotProps={{ primary: { variant: 'body2', sx: { fontWeight: 600 } } }}
                />
              </ListItemButton>
            </ListItem>
          ))}
        </List>
      </Box>
      <Box sx={{ mt: 'auto', pt: 6, px: 1.5 }}>
        <Typography variant="caption" sx={{ color: '#b6c8e2' }}>
          Banking workspace
        </Typography>
      </Box>
    </Box>
  )
}
