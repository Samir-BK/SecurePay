import DashboardOutlinedIcon from '@mui/icons-material/DashboardOutlined'
import AccountBalanceWalletOutlinedIcon from '@mui/icons-material/AccountBalanceWalletOutlined'
import SwapHorizOutlinedIcon from '@mui/icons-material/SwapHorizOutlined'
import ReceiptLongOutlinedIcon from '@mui/icons-material/ReceiptLongOutlined'
import PolicyOutlinedIcon from '@mui/icons-material/PolicyOutlined'
import AddCardOutlinedIcon from '@mui/icons-material/AddCardOutlined'
import type { WorkspaceKind } from '@/types/ui'

export interface NavigationItem {
  label: string
  path: string
  icon: typeof DashboardOutlinedIcon
}

export const navigation: Record<WorkspaceKind, NavigationItem[]> = {
  customer: [
    { label: 'Dashboard', path: '/dashboard', icon: DashboardOutlinedIcon },
    { label: 'Accounts', path: '/accounts', icon: AccountBalanceWalletOutlinedIcon },
    { label: 'Transfers', path: '/transfers', icon: SwapHorizOutlinedIcon },
    { label: 'Payments', path: '/payments', icon: ReceiptLongOutlinedIcon },
  ],
  admin: [
    { label: 'Dashboard', path: '/admin/dashboard', icon: DashboardOutlinedIcon },
    { label: 'Funding', path: '/admin/funding', icon: AddCardOutlinedIcon },
    { label: 'Fraud reviews', path: '/admin/fraud-reviews', icon: PolicyOutlinedIcon },
    { label: 'Audit history', path: '/admin/audit-logs', icon: ReceiptLongOutlinedIcon },
  ],
}
