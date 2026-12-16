import ShieldOutlinedIcon from '@mui/icons-material/ShieldOutlined'
import Card from '@mui/material/Card'
import CardContent from '@mui/material/CardContent'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'

export function InitializationPage() {
  return (
    <Card variant="outlined">
      <CardContent sx={{ p: { xs: 3, md: 5 } }}>
        <Stack spacing={2}>
          <ShieldOutlinedIcon color="primary" fontSize="large" aria-hidden="true" />
          <Typography variant="h4" component="h1" sx={{ fontWeight: 700 }}>
            SecurePay
          </Typography>
          <Typography variant="h6" component="p">
            Application foundation
          </Typography>
          <Typography color="text.secondary">
            The frontend is ready for the next milestone.
          </Typography>
        </Stack>
      </CardContent>
    </Card>
  )
}
