import { describe, expect, it } from 'vitest'
import { loginSchema, registerSchema } from '@/schemas/auth'
const valid = {
  firstName: ' Ada ',
  lastName: 'Lovelace',
  email: 'ada@example.test',
  password: 'a strong password',
}
describe('backend authentication contracts', () => {
  it('trims identity fields but preserves passwords', () => {
    expect(registerSchema.parse(valid).firstName).toBe('Ada')
    expect(loginSchema.parse({ email: ' ada@example.test ', password: ' secret ' }).password).toBe(
      ' secret ',
    )
  })
  it.each([
    { password: 'short' },
    { password: 'é'.repeat(37) },
    { firstName: ' ' },
    { lastName: 'x'.repeat(101) },
    { email: 'invalid' },
    { password: ' '.repeat(12) },
  ])('rejects invalid registration %j', (patch) => {
    expect(registerSchema.safeParse({ ...valid, ...patch }).success).toBe(false)
  })
  it('accepts 72 UTF-8 bytes and old short login passwords', () => {
    expect(registerSchema.safeParse({ ...valid, password: 'é'.repeat(36) }).success).toBe(true)
    expect(loginSchema.safeParse({ email: valid.email, password: 'short' }).success).toBe(true)
  })
})
