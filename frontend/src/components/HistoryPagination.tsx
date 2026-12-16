import Button from '@mui/material/Button'
import MenuItem from '@mui/material/MenuItem'
import Stack from '@mui/material/Stack'
import TextField from '@mui/material/TextField'
import Typography from '@mui/material/Typography'
export function HistoryPagination({
  page,
  size,
  totalPages,
  totalElements,
  busy,
  onPage,
  onSize,
}: {
  page: number
  size: number
  totalPages: number
  totalElements: bigint
  busy: boolean
  onPage: (page: number) => void
  onSize: (size: number) => void
}) {
  return (
    <Stack
      direction={{ xs: 'column', sm: 'row' }}
      spacing={2}
      useFlexGap
      sx={{ alignItems: { xs: 'stretch', sm: 'center' }, flexWrap: 'wrap', mt: 3 }}
    >
      <Typography sx={{ flex: '1 1 auto', minWidth: 0, overflowWrap: 'anywhere' }}>
        Page {page + 1}
        {page > 0 && page >= totalPages
          ? ' (outside current results)'
          : ` of ${Math.max(1, totalPages)}`}{' '}
        · {totalElements.toString()} records
      </Typography>
      <TextField
        select
        label="Rows per page"
        value={size}
        size="small"
        disabled={busy}
        onChange={(event) => onSize(Number(event.target.value))}
        sx={{ minWidth: 140 }}
      >
        {[10, 20, 50, 100].map((value) => (
          <MenuItem key={value} value={value}>
            {value}
          </MenuItem>
        ))}
      </TextField>
      <Button disabled={busy || page === 0} onClick={() => onPage(0)}>
        First page
      </Button>
      <Button disabled={busy || page === 0} onClick={() => onPage(page - 1)}>
        Previous page
      </Button>
      <Button
        disabled={busy || page + 1 >= totalPages || (page + 1) * size > 2147483647}
        onClick={() => onPage(page + 1)}
      >
        Next page
      </Button>
    </Stack>
  )
}
