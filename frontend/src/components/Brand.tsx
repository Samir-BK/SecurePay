import Box from '@mui/material/Box'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import mark from '@/assets/securepay.svg'

export function Brand() {
  return (
    <Stack direction="row" spacing={1.5} sx={{ alignItems: 'center' }}>
      <Box component="img" src={mark} alt="" width={32} height={32} />
      <Typography component="span" variant="h6" sx={{ fontWeight: 700 }}>
        SecurePay
      </Typography>
    </Stack>
  )
}
