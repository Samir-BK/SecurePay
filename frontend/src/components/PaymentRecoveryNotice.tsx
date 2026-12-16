import { useContext } from 'react'
import Alert from '@mui/material/Alert'
import Button from '@mui/material/Button'
import { Link } from 'react-router-dom'
import { TransferContext } from '@/context/transfer-context'
export function PaymentRecoveryNotice() {
  const transfer = useContext(TransferContext)
  const unresolved =
    transfer?.blockedByRecovery ||
    (transfer?.intent && !['completed', 'rejected'].includes(transfer.intent.phase))
  if (!unresolved) return null
  return (
    <Alert severity="warning" sx={{ mb: 3 }}>
      A transfer outcome is unresolved. Compare the payment ID, source, recipient, amount and
      creation time. A similar history record alone does not prove which request completed. Viewing
      history does not clear the recovery warning. Do not send a replacement payment.{' '}
      <Button component={Link} to="/transfers">
        Return to transfer recovery
      </Button>
    </Alert>
  )
}
