import { alpha, createTheme } from '@mui/material/styles'

export const accessibilityColors = { focus: '#2458a6', inputBorder: '#73839a' }
const focusRing = {
  outline: `3px solid ${accessibilityColors.focus}`,
  outlineOffset: 3,
  boxShadow: '0 0 0 3px #ffffff',
}

export const theme = createTheme({
  spacing: 8,
  palette: {
    primary: { main: '#173d75', dark: '#0b1e3d', light: '#e8eff8', contrastText: '#ffffff' },
    secondary: { main: '#067a75', dark: '#045f5b', contrastText: '#ffffff' },
    background: { default: '#f4f7fb', paper: '#ffffff' },
    text: { primary: '#152a46', secondary: '#53657a' },
    divider: '#dce4ef',
    success: { main: '#147d5b' },
    warning: { main: '#995600' },
    error: { main: '#b42318' },
    info: { main: '#2458a6' },
  },
  typography: {
    fontFamily: 'system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif',
    h1: { fontSize: '2rem', lineHeight: 1.2, fontWeight: 750, letterSpacing: '-0.035em' },
    h2: { fontSize: '1.5rem', lineHeight: 1.3, fontWeight: 700, letterSpacing: '-0.025em' },
    h3: { fontSize: '1.25rem', lineHeight: 1.4, fontWeight: 700 },
    h6: { fontSize: '1rem', lineHeight: 1.5, fontWeight: 700 },
    body1: { fontSize: '0.95rem', lineHeight: 1.7 },
    body2: { fontSize: '0.875rem', lineHeight: 1.6 },
    button: { textTransform: 'none', fontWeight: 650 },
    overline: { fontSize: '0.7rem', letterSpacing: '0.12em', fontWeight: 700 },
  },
  shape: { borderRadius: 12 },
  components: {
    MuiCssBaseline: {
      styleOverrides: {
        body: { minWidth: 320 },
        '*, *::before, *::after': { boxSizing: 'border-box' },
        '[id], input, button, a, [tabindex]': { scrollMarginTop: 96 },
        'a:focus-visible, button:focus-visible, [tabindex]:focus-visible': focusRing,
        '@media (prefers-reduced-motion: reduce)': {
          '*, *::before, *::after': {
            animationDuration: '0.01ms !important',
            transitionDuration: '0.01ms !important',
          },
        },
      },
    },
    MuiButton: {
      defaultProps: { disableElevation: true },
      styleOverrides: {
        root: {
          minHeight: 44,
          borderRadius: 8,
          paddingInline: 20,
          // Enabled controls must not fade through low-contrast disabled colors.
          transition: 'box-shadow 150ms ease',
          '&.Mui-focusVisible': focusRing,
        },
      },
    },
    MuiIconButton: {
      styleOverrides: { root: { minWidth: 44, minHeight: 44, '&.Mui-focusVisible': focusRing } },
    },
    MuiPaper: {
      defaultProps: { elevation: 0 },
      styleOverrides: { outlined: { borderColor: '#dce4ef' } },
    },
    MuiCard: { defaultProps: { variant: 'outlined' } },
    MuiAppBar: {
      defaultProps: { elevation: 0, color: 'inherit' },
      styleOverrides: { root: { borderBottom: '1px solid #dce4ef' } },
    },
    MuiToolbar: { styleOverrides: { root: { minHeight: 72 } } },
    MuiChip: {
      styleOverrides: { root: { borderRadius: 6, fontWeight: 650 }, sizeSmall: { height: 26 } },
    },
    MuiAlert: {
      styleOverrides: {
        root: { borderRadius: 10, minWidth: 0 },
        message: { minWidth: 0, overflowWrap: 'anywhere' },
      },
    },
    MuiMenuItem: {
      styleOverrides: { root: { minHeight: 44, whiteSpace: 'normal', overflowWrap: 'anywhere' } },
    },
    MuiLink: { defaultProps: { underline: 'hover' } },
    MuiListItemButton: {
      styleOverrides: {
        root: {
          minHeight: 48,
          borderRadius: 8,
          marginBottom: 4,
          '&.Mui-focusVisible': focusRing,
          '&.active': {
            backgroundColor: alpha('#ffffff', 0.12),
            boxShadow: 'inset 3px 0 0 #6ed6cb',
          },
          '&.active:hover': { backgroundColor: alpha('#ffffff', 0.17) },
        },
      },
    },
    MuiOutlinedInput: {
      styleOverrides: {
        root: {
          borderRadius: 8,
          '&:not(.Mui-disabled):not(.Mui-error) .MuiOutlinedInput-notchedOutline': {
            borderColor: accessibilityColors.inputBorder,
          },
          '&:hover:not(.Mui-disabled):not(.Mui-error) .MuiOutlinedInput-notchedOutline': {
            borderColor: '#53657a',
          },
          '&.Mui-focused:not(.Mui-error) .MuiOutlinedInput-notchedOutline': {
            borderColor: '#173d75',
          },
        },
      },
    },
  },
})
