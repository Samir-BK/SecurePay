import { z } from 'zod'
import { useState } from 'react'
import Alert from '@mui/material/Alert'
import Button from '@mui/material/Button'
import Stack from '@mui/material/Stack'
import TextField from '@mui/material/TextField'
import { Navigate, useLocation } from 'react-router-dom'
import { PageHeader } from '@/components/PageHeader'
import { usePageTitle } from '@/hooks/usePageTitle'
import { useAuth } from '@/hooks/useAuth'
import { useZodForm } from '@/hooks/useZodForm'
import { loginSchema, registerSchema } from '@/schemas/auth'
import type { RegisterRequest } from '@/schemas/auth'
import { accountIdSchema } from '@/schemas/identifiers'
import { authError, validationFields } from '@/utils/auth-errors'
export function AuthPage({ mode }: { mode: 'login' | 'register' }) {
  return <AuthForm key={mode} mode={mode} />
}
function AuthForm({ mode }: { mode: 'login' | 'register' }) {
  const signup = mode === 'register'
  const title = signup ? 'Create account' : 'Sign in'
  usePageTitle(title)
  const auth = useAuth()
  const location = useLocation()
  const [error, setError] = useState('')
  const [registered, setRegistered] = useState(false)
  const form = useZodForm<RegisterRequest>(
    signup ? registerSchema : loginSchema.extend({ firstName: z.string(), lastName: z.string() }),
    { defaultValues: { email: '', password: '', firstName: '', lastName: '' } },
  )
  const bindField = (field: keyof RegisterRequest) => {
    const { ref, ...props } = form.register(field)
    return { ...props, inputRef: ref }
  }
  if (auth.user) {
    const home = auth.user.role === 'ADMIN' ? '/admin/dashboard' : '/dashboard'
    const from: unknown = (location.state as { from?: unknown } | null)?.from
    const allowed =
      auth.user.role === 'ADMIN'
        ? ['/admin/dashboard', '/admin/funding']
        : ['/dashboard', '/accounts', '/transfers', '/payments']
    return (
      <Navigate
        to={
          typeof from === 'string' &&
          (allowed.includes(from) ||
            (auth.user.role === 'CUSTOMER' &&
              /^\/(accounts|payments)\/[^/]+$/.test(from) &&
              accountIdSchema.safeParse(from.split('/')[2]).success) ||
            (auth.user.role === 'ADMIN' &&
              /^\/admin\/payments\/[^/]+$/.test(from) &&
              accountIdSchema.safeParse(from.split('/')[3]).success))
            ? from
            : home
        }
        replace
      />
    )
  }
  const submit = form.handleSubmit(async (values) => {
    setError('')
    try {
      if (signup) {
        const { authApi } = await import('@/api/auth')
        await authApi.register(values)
        form.reset()
        setRegistered(true)
      } else await auth.login({ email: values.email, password: values.password })
    } catch (e) {
      setError(authError(e))
      form.setValue('password', '')
      for (const field of validationFields(e)) {
        if (
          field === 'email' ||
          field === 'password' ||
          (signup && (field === 'firstName' || field === 'lastName'))
        )
          form.setError(field, { type: 'server', message: 'Please check this field.' })
      }
    }
  })
  return (
    <>
      <PageHeader
        title={title}
        eyebrow="Welcome to SecurePay"
        description={
          signup ? 'Register for a customer workspace.' : 'Access your financial workspace.'
        }
      />
      {auth.sessionIssue && <Alert severity="warning">{auth.sessionIssue}</Alert>}
      {auth.expired && (
        <Alert severity="warning">Your session expired. Please sign in again.</Alert>
      )}
      {registered && <Alert severity="success">Registration complete. Sign in to continue.</Alert>}
      {error && <Alert severity="error">{error}</Alert>}
      <Stack
        component="form"
        noValidate
        onSubmit={(e) => {
          void submit(e)
        }}
        spacing={3}
        sx={{ mt: 3 }}
        aria-label={title}
      >
        {signup && (
          <>
            <TextField
              label="First name"
              autoComplete="given-name"
              {...bindField('firstName')}
              error={!!form.formState.errors.firstName}
              helperText={form.formState.errors.firstName?.message}
              required
              disabled={form.formState.isSubmitting}
            />
            <TextField
              label="Last name"
              autoComplete="family-name"
              {...bindField('lastName')}
              error={!!form.formState.errors.lastName}
              helperText={form.formState.errors.lastName?.message}
              required
              disabled={form.formState.isSubmitting}
            />
          </>
        )}
        <TextField
          label="Email"
          type="email"
          autoComplete="username"
          {...bindField('email')}
          error={!!form.formState.errors.email}
          helperText={form.formState.errors.email?.message}
          required
          disabled={form.formState.isSubmitting}
        />
        <TextField
          label="Password"
          type="password"
          autoComplete={signup ? 'new-password' : 'current-password'}
          {...bindField('password')}
          error={!!form.formState.errors.password}
          helperText={
            form.formState.errors.password?.message ??
            (signup ? 'At least 12 characters, at most 72 UTF-8 bytes.' : undefined)
          }
          required
          disabled={form.formState.isSubmitting}
        />
        <Button
          type="submit"
          variant="contained"
          disabled={form.formState.isSubmitting || auth.busy}
        >
          {form.formState.isSubmitting ? 'Please wait…' : title}
        </Button>
      </Stack>
    </>
  )
}
