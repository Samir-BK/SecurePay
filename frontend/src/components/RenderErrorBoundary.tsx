import { Component, createRef } from 'react'
import type { PropsWithChildren } from 'react'
interface Props extends PropsWithChildren {
  onRecover?: () => void
}
export class RenderErrorBoundary extends Component<Props, { failed: boolean }> {
  override state = { failed: false }
  private heading = createRef<HTMLHeadingElement>()
  static getDerivedStateFromError() {
    return { failed: true }
  }
  override componentDidCatch() {
    this.heading.current?.focus()
  }
  override render() {
    if (!this.state.failed) return this.props.children
    return (
      <main
        id="main-content"
        aria-labelledby="page-title"
        style={{ maxWidth: 720, margin: '0 auto', padding: 24, overflowWrap: 'anywhere' }}
      >
        <h1 id="page-title" ref={this.heading} tabIndex={-1}>
          Application unavailable
        </h1>
        <div role="alert">
          <p>
            This screen could not be displayed safely. Keep this tab open if a financial request was
            in progress: its outcome may be unknown.
          </p>
          <p>
            Verify the original transfer or simulated funding request before sending any
            replacement. Returning to recovery does not submit a payment.
          </p>
        </div>
        {this.props.onRecover && (
          <button
            type="button"
            style={{ minHeight: 44, padding: '8px 16px' }}
            onClick={() => {
              this.props.onRecover?.()
              this.setState({ failed: false })
            }}
          >
            Open recovery screen
          </button>
        )}
      </main>
    )
  }
}
