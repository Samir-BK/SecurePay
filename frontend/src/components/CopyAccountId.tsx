import { useState } from 'react'
import Button from '@mui/material/Button'
import Typography from '@mui/material/Typography'

/** Funding takes this ID, not the account number. */
export function CopyAccountId({ id }: { id: string }) {
  const [message, setMessage] = useState('')
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(id)
      setMessage('Account ID copied')
    } catch {
      setMessage('Copy failed. Select the ID and copy it manually.')
    }
  }
  return (
    <>
      <span style={{ fontFamily: 'monospace' }}>{id}</span>
      <Button size="small" variant="outlined" sx={{ ml: { sm: 2 } }} onClick={() => void copy()}>
        Copy account ID
      </Button>
      <Typography role="status" variant="body2">
        {message}
      </Typography>
    </>
  )
}
