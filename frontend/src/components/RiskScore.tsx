import Box from '@mui/material/Box'

/** Decorative comparison of score and threshold; the same numbers are listed as text. */
export function RiskScore({ score, threshold }: { score: string; threshold: string | null }) {
  return (
    <Box aria-hidden sx={{ position: 'relative', my: 2, maxWidth: 560 }}>
      <Box sx={{ height: 10, borderRadius: 5, bgcolor: 'primary.light', overflow: 'hidden' }}>
        <Box sx={{ height: 1, width: `${Number(score) * 100}%`, bgcolor: 'primary.main' }} />
      </Box>
      {threshold !== null && (
        <Box
          sx={{
            position: 'absolute',
            top: -4,
            left: `${Number(threshold) * 100}%`,
            width: 3,
            height: 18,
            bgcolor: 'text.primary',
          }}
        />
      )}
    </Box>
  )
}
