import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import App from '@/App'
import { AppProviders } from '@/context/AppProviders'

function renderApp(path = '/') {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <AppProviders>
        <App />
      </AppProviders>
    </MemoryRouter>,
  )
}

describe('application shell', () => {
  it('renders the initialization page with the application providers', async () => {
    renderApp()
    expect(screen.getByRole('banner')).toBeInTheDocument()
    expect(screen.getByRole('main')).toBeInTheDocument()
    expect(await screen.findByRole('heading', { level: 1, name: 'SecurePay' })).toBeVisible()
    expect(screen.getByText('The frontend is ready for the next milestone.')).toBeVisible()
  })

  it('offers working navigation home from an unknown route', async () => {
    const user = userEvent.setup()
    renderApp('/unknown')
    expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeVisible()
    await user.click(screen.getByRole('link', { name: 'Return home' }))
    expect(await screen.findByRole('heading', { level: 1, name: 'SecurePay' })).toBeVisible()
  })
})
