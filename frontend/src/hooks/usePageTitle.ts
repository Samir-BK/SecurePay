import { useEffect } from 'react'
import { useLocation } from 'react-router-dom'

export function usePageTitle(title: string) {
  const { pathname } = useLocation()
  useEffect(() => {
    document.title = `${title} | SecurePay`
    document.dispatchEvent(new CustomEvent('securepay:page-ready', { detail: title }))
  }, [title, pathname])
}
