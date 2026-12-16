import { useRef, useState } from 'react'
import Alert from '@mui/material/Alert'
import Button from '@mui/material/Button'
import Dialog from '@mui/material/Dialog'
import DialogTitle from '@mui/material/DialogTitle'
import DialogContent from '@mui/material/DialogContent'
import DialogContentText from '@mui/material/DialogContentText'
import DialogActions from '@mui/material/DialogActions'
import { useIsMutating, useQueryClient } from '@tanstack/react-query'
import { accountKeys, useCreateAccount } from '@/hooks/useAccounts'
import { useAuth } from '@/hooks/useAuth'
import { accountError } from '@/utils/account-errors'
export function CreateAccountDialog() {
  const [open, setOpen] = useState(false)
  const [created, setCreated] = useState(false)
  const mutation = useCreateAccount()
  const inFlight = useRef(false)
  const cache = useQueryClient()
  const { user } = useAuth()
  const creating = useIsMutating({ mutationKey: ['create-account', user?.id ?? ''] }) > 0
  const submit = () => {
    if (inFlight.current || mutation.isError || mutation.isSuccess) return
    inFlight.current = true
    mutation.mutate(undefined, {
      onSuccess: () => {
        setOpen(false)
        setCreated(true)
      },
      onSettled: () => {
        inFlight.current = false
      },
    })
  }
  const close = () => {
    if (!inFlight.current) setOpen(false)
  }
  return (
    <>
      <Button
        variant="contained"
        disabled={creating}
        onClick={() => {
          mutation.reset()
          setCreated(false)
          setOpen(true)
        }}
      >
        Create account
      </Button>
      {created && (
        <Alert severity="success" sx={{ mt: 2 }}>
          Account created successfully.
        </Alert>
      )}
      <Dialog
        open={open}
        onClose={close}
        aria-labelledby="create-account-title"
        aria-describedby="create-account-description"
        fullWidth
        maxWidth="xs"
      >
        <DialogTitle id="create-account-title">Create a EUR account</DialogTitle>
        <DialogContent>
          <DialogContentText id="create-account-description">
            Your new account will have a zero balance, EUR currency and Active status. The account
            number is generated automatically.
          </DialogContentText>
          {mutation.isError && (
            <Alert severity="error" sx={{ mt: 2 }}>
              {accountError(mutation.error).retry
                ? 'Creation could not be confirmed. Refresh accounts before trying again; the account may already exist.'
                : accountError(mutation.error).description}
            </Alert>
          )}
        </DialogContent>
        <DialogActions>
          <Button onClick={close} disabled={mutation.isPending}>
            Cancel
          </Button>
          {mutation.isError ? (
            <Button
              onClick={() => {
                void cache.invalidateQueries({ queryKey: accountKeys.all(user?.id ?? '') })
                setOpen(false)
              }}
            >
              Refresh accounts
            </Button>
          ) : (
            <Button onClick={submit} variant="contained" disabled={mutation.isPending}>
              {mutation.isPending ? 'Creating…' : 'Confirm creation'}
            </Button>
          )}
        </DialogActions>
      </Dialog>
    </>
  )
}
