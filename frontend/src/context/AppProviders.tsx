import { useState } from 'react'
import type { PropsWithChildren } from 'react'
import { QueryClientProvider } from '@tanstack/react-query'
import CssBaseline from '@mui/material/CssBaseline'
import { ThemeProvider } from '@mui/material/styles'
import { createQueryClient } from '@/config/query-client'
import { TransferProvider } from '@/context/TransferProvider'
import { AuthProvider } from '@/context/AuthProvider'
import { theme } from '@/theme/theme'

export function AppProviders({ children }: PropsWithChildren) {
  const [queryClient] = useState(createQueryClient)

  return (
    <ThemeProvider theme={theme}>
      <CssBaseline />
      <QueryClientProvider client={queryClient}>
        <AuthProvider>
          <TransferProvider>{children}</TransferProvider>
        </AuthProvider>
      </QueryClientProvider>
    </ThemeProvider>
  )
}
