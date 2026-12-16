import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router-dom'
import '@/config/env'
import App from '@/App'
import { RenderErrorBoundary } from '@/components/RenderErrorBoundary'
import { AppProviders } from '@/context/AppProviders'

const root = document.getElementById('root')
if (!root) throw new Error('Application root element is missing')

createRoot(root).render(
  <StrictMode>
    <BrowserRouter>
      <RenderErrorBoundary>
        <AppProviders>
          <App />
        </AppProviders>
      </RenderErrorBoundary>
    </BrowserRouter>
  </StrictMode>,
)
