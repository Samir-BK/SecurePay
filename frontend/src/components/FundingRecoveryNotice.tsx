import { useContext } from 'react'
import Alert from '@mui/material/Alert'
import Button from '@mui/material/Button'
import { Link } from 'react-router-dom'
import { FundingContext } from '@/context/funding-context'
export function FundingRecoveryNotice() {
  const funding = useContext(FundingContext)
  if (
    !funding?.blockedByRecovery &&
    (!funding?.intent || ['completed', 'rejected'].includes(funding.intent.phase))
  )
    return null
  return (
    <Alert severity="warning" sx={{ mb: 3 }}>
      A simulated funding outcome is unresolved. Inspect the exact payment ID, destination, amount
      and creation time. Viewing payment details does not clear the original recovery warning. Do
      not issue replacement funding.{' '}
      <Button component={Link} to="/admin/funding">
        Return to funding recovery
      </Button>
    </Alert>
  )
}
