import Box from '@mui/material/Box'
import Typography from '@mui/material/Typography'
import type { PropsWithChildren, ReactNode } from 'react'

/** Aligned label and value rows. Stacks on narrow screens. */
export function DetailList({ children }: PropsWithChildren) {
  return (
    <Box component="dl" sx={{ m: 0 }}>
      {children}
    </Box>
  )
}

export function Detail({ label, children }: { label: string; children: ReactNode }) {
  return (
    <Box
      data-detail
      sx={{
        display: 'grid',
        gridTemplateColumns: { xs: 'minmax(0, 1fr)', sm: '210px minmax(0, 1fr)' },
        columnGap: 3,
        py: 1,
        borderTop: 1,
        borderColor: 'divider',
        '&:first-of-type': { borderTop: 0 },
      }}
    >
      <Typography component="dt" variant="body2" color="text.secondary">
        {label}
        {/* Read and copied as "Label: value"; the columns make the colon unnecessary on screen. */}
        <Box
          component="span"
          sx={{
            position: 'absolute',
            width: '1px',
            height: '1px',
            overflow: 'hidden',
            clipPath: 'inset(50%)',
            whiteSpace: 'pre',
          }}
        >
          {': '}
        </Box>
      </Typography>
      <Typography component="dd" sx={{ m: 0, overflowWrap: 'anywhere', whiteSpace: 'pre-wrap' }}>
        {children}
      </Typography>
    </Box>
  )
}

export function TechnicalDetails({ children }: PropsWithChildren) {
  return (
    <Box component="details" sx={{ mt: 2 }}>
      <Box
        component="summary"
        sx={{
          cursor: 'pointer',
          py: 1.5,
          color: 'primary.main',
          fontWeight: 650,
          '&:focus-visible': { outline: '3px solid', outlineColor: 'info.main' },
        }}
      >
        Technical details
      </Box>
      <DetailList>{children}</DetailList>
    </Box>
  )
}
