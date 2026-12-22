import Chip from '@mui/material/Chip'
import type { ChipProps } from '@mui/material/Chip'
import type { UiStatus } from '@/types/ui'

const presentation: Record<UiStatus, { label: string; color: ChipProps['color'] }> = {
  PROCESSING: { label: 'Processing', color: 'info' },
  UNDER_REVIEW: { label: 'Under review', color: 'warning' },
  UNSUCCESSFUL: { label: 'Unsuccessful', color: 'error' },
  PREVIEW: { label: 'Preview', color: 'default' },
  PENDING: { label: 'Pending', color: 'warning' },
  COMPLETED: { label: 'Completed', color: 'success' },
  REJECTED: { label: 'Rejected', color: 'error' },
  ACTIVE: { label: 'Active', color: 'success' },
  FROZEN: { label: 'Frozen', color: 'info' },
  CLOSED: { label: 'Closed', color: 'default' },
}

export function StatusChip({ status }: { status: UiStatus }) {
  const { label, color } = presentation[status]
  return (
    <Chip
      label={label}
      aria-label={`Status: ${label}`}
      color={color}
      variant="outlined"
      size="small"
    />
  )
}
