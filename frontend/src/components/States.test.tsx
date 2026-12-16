import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import Button from '@mui/material/Button'
import { describe, expect, it, vi } from 'vitest'
import { AppProviders } from '@/context/AppProviders'
import { EmptyState } from './EmptyState'
import { ErrorState } from './ErrorState'
import { LoadingState } from './LoadingState'
import { StatusChip } from './StatusChip'
import { PageHeader } from './PageHeader'
import type { UiStatus } from '@/types/ui'

it('announces loading with a readable status message', () => {
  render(
    <AppProviders>
      <LoadingState label="Loading content…" />
    </AppProviders>,
  )
  expect(screen.getByRole('status')).toHaveAttribute('aria-live', 'polite')
  expect(screen.getByText('Loading content…')).toBeVisible()
})

it('renders an empty state and its supplied keyboard action', async () => {
  const user = userEvent.setup()
  const action = vi.fn()
  render(
    <AppProviders>
      <EmptyState
        title="Nothing to show"
        description="Items will appear here."
        action={<Button onClick={action}>Continue</Button>}
      />
    </AppProviders>,
  )
  expect(screen.getByRole('heading', { level: 2, name: 'Nothing to show' })).toBeVisible()
  await user.tab()
  await user.keyboard('{Enter}')
  expect(action).toHaveBeenCalledTimes(1)
})

it('announces errors and invokes retry only when requested', async () => {
  const user = userEvent.setup()
  const retry = vi.fn()
  render(
    <AppProviders>
      <ErrorState title="Could not load content" description="Please try again." onRetry={retry} />
    </AppProviders>,
  )
  expect(screen.getByRole('alert', { name: 'Could not load content' })).toBeVisible()
  expect(retry).not.toHaveBeenCalled()
  await user.click(screen.getByRole('button', { name: 'Try again' }))
  expect(retry).toHaveBeenCalledTimes(1)
})

it('does not show an inert retry button without a callback', () => {
  render(
    <AppProviders>
      <ErrorState />
    </AppProviders>,
  )
  expect(screen.queryByRole('button')).not.toBeInTheDocument()
})

it('provides a single level-one page heading and description', () => {
  render(
    <AppProviders>
      <PageHeader title="Workspace" eyebrow="Preview" description="Page description" />
    </AppProviders>,
  )
  expect(screen.getByRole('heading', { level: 1, name: 'Workspace' })).toHaveAttribute(
    'id',
    'page-title',
  )
  expect(screen.getByText('Page description')).toBeVisible()
})

describe('status labels', () => {
  it.each<[UiStatus, string]>([
    ['PREVIEW', 'Preview'],
    ['PENDING', 'Pending'],
    ['COMPLETED', 'Completed'],
    ['REJECTED', 'Rejected'],
    ['ACTIVE', 'Active'],
    ['FROZEN', 'Frozen'],
    ['CLOSED', 'Closed'],
  ])('renders %s with text rather than relying on color alone', (status, label) => {
    render(
      <AppProviders>
        <StatusChip status={status} />
      </AppProviders>,
    )
    expect(screen.getByLabelText(`Status: ${label}`)).toBeVisible()
    expect(screen.getByText(label)).toBeVisible()
  })
})
