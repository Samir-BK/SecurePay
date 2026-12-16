import { z } from 'zod'
const email = z
  .string()
  .trim()
  .min(1, 'Email is required')
  .max(254)
  .email('Enter a valid email address')
const password = z
  .string()
  .min(1, 'Password is required')
  .max(72)
  .refine((v) => v.trim().length > 0, 'Password is required')
  .refine(
    (v) => new TextEncoder().encode(v).length <= 72,
    'Password must not exceed 72 UTF-8 bytes',
  )
export const loginSchema = z.object({ email, password })
export const registerSchema = loginSchema.extend({
  firstName: z.string().trim().min(1, 'First name is required').max(100),
  lastName: z.string().trim().min(1, 'Last name is required').max(100),
  password: password.refine((v) => v.length >= 12, 'Password must contain at least 12 characters'),
})
export type LoginRequest = z.infer<typeof loginSchema>
export type RegisterRequest = z.infer<typeof registerSchema>
export const userSchema = z.object({
  id: z.string().uuid(),
  firstName: z.string(),
  lastName: z.string(),
  email: z.string(),
  role: z.enum(['CUSTOMER', 'ADMIN']),
  status: z.enum(['ACTIVE', 'SUSPENDED', 'DISABLED']),
  createdAt: z.string(),
})
export const authResponseSchema = z.object({
  accessToken: z.string().min(1),
  tokenType: z.literal('Bearer'),
  expiresIn: z.number().positive(),
  user: userSchema,
})
export type User = z.infer<typeof userSchema>
