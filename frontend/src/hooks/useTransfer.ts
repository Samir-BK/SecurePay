import { useContext } from 'react'
import { TransferContext } from '@/context/transfer-context'
export function useTransfer() {
  const state = useContext(TransferContext)
  if (!state) throw new Error('TransferProvider is required')
  return state
}
