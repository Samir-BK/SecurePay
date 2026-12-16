import Box from '@mui/material/Box'
import Button from '@mui/material/Button'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import Typography from '@mui/material/Typography'
import { Link } from 'react-router-dom'
import { StatusChip } from '@/components/StatusChip'
import type { Account } from '@/schemas/account'
import { formatMoney } from '@/utils/money'
export function AccountCards({ accounts }: { accounts: Account[] }) {
  return (
    <Box
      component="ul"
      aria-label="Your accounts"
      sx={{
        listStyle: 'none',
        p: 0,
        m: 0,
        display: 'grid',
        gridTemplateColumns: { xs: '1fr', md: 'repeat(2, minmax(0, 1fr))' },
        gap: 3,
      }}
    >
      {accounts.map((account) => (
        <Paper component="li" variant="outlined" key={account.id} sx={{ p: 3, minWidth: 0 }}>
          <Stack
            direction="row"
            sx={{ alignItems: 'center', justifyContent: 'space-between', gap: 2, mb: 2 }}
          >
            <Typography component="h2" variant="h3">
              EUR account
            </Typography>
            <StatusChip status={account.status} />
          </Stack>
          <Typography sx={{ fontFamily: 'monospace', overflowWrap: 'anywhere' }}>
            {account.accountNumber}
          </Typography>
          <Typography variant="h2" component="p" sx={{ my: 2, overflowWrap: 'anywhere' }}>
            {formatMoney(account.balance)}
          </Typography>
          <Typography color="text.secondary" sx={{ mb: 2 }}>
            Currency: {account.currency}
          </Typography>
          <Button
            component={Link}
            to={`/accounts/${account.id}`}
            variant="outlined"
            aria-label={`View account ${account.accountNumber}`}
          >
            View details
          </Button>
        </Paper>
      ))}
    </Box>
  )
}
