import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useLocation } from 'react-router-dom'
export function RouteAccessibility() {
  const { pathname } = useLocation()
  const previous = useRef(pathname)
  const pending = useRef(false)
  const [announcement, setAnnouncement] = useState('')
  useLayoutEffect(() => {
    if (previous.current !== pathname) {
      pending.current = true
      previous.current = pathname
    }
  }, [pathname])
  useEffect(() => {
    const ready = (event: Event) => {
      if (!pending.current) return
      const title: unknown = (event as CustomEvent<unknown>).detail
      if (typeof title !== 'string') return
      const heading = document.getElementById('page-title')
      if (!heading) return
      heading.tabIndex = -1
      heading.focus()
      setAnnouncement(title)
      pending.current = false
    }
    document.addEventListener('securepay:page-ready', ready)
    return () => document.removeEventListener('securepay:page-ready', ready)
  }, [])
  return (
    <div
      aria-live="polite"
      aria-atomic="true"
      style={{
        position: 'absolute',
        width: 1,
        height: 1,
        padding: 0,
        margin: -1,
        overflow: 'hidden',
        clipPath: 'inset(50%)',
        whiteSpace: 'nowrap',
      }}
    >
      {announcement}
    </div>
  )
}
