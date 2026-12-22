import { z } from 'zod'
const schema = z.object({
  baseURL: z.string().regex(/^http:\/\/127\.0\.0\.1:\d+$/),
  project: z.string().regex(/^securepay-phase7-test-[a-f0-9]{12}$/),
  worker: z.string().regex(/^[a-f0-9]{64}$/),
  adminEmail: z.string().email(),
  adminPassword: z.string().min(12),
  secondAdminEmail: z.string().email().optional(),
  secondAdminPassword: z.string().min(12).optional(),
  queuePaymentIds: z.array(z.string().uuid()).optional(),
})
const parsed = schema.safeParse(
  JSON.parse(process.env['SECUREPAY_ASYNC_E2E_FIXTURE'] ?? '{}') as unknown,
)
if (!parsed.success) throw new Error('Use the isolated Phase 7 lifecycle runner with --browser')
export const fixture = parsed.data
