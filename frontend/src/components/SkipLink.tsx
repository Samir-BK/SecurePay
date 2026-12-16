import Link from '@mui/material/Link'

export function SkipLink() {
  return (
    <Link
      href="#main-content"
      onClick={(event) => {
        event.preventDefault()
        document.getElementById('main-content')?.focus()
      }}
      sx={{
        position: 'fixed',
        top: 8,
        left: 8,
        zIndex: 1600,
        transform: 'translateY(-200%)',
        bgcolor: 'background.paper',
        color: 'primary.dark',
        p: 1.5,
        borderRadius: 1,
        boxShadow: 3,
        '&:focus': { transform: 'translateY(0)' },
      }}
    >
      Skip to main content
    </Link>
  )
}
