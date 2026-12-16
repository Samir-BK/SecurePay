import { z } from 'zod'
// No arbitrary target URL: only the disposable runner may supply a loopback origin/container.
const raw = process.env['SECUREPAY_E2E_FIXTURE']
if (!raw) throw new Error('Use npm run test:fullstack to provision an isolated browser environment')
export const fixture = z
  .object({
    baseURL: z.string().regex(/^http:\/\/127\.0\.0\.1:\d+$/),
    container: z.string().regex(/^securepay-auth-smoke-[a-f0-9]{12}$/),
    adminEmail: z.string().email(),
    adminPassword: z.string().min(12),
  })
  .parse(JSON.parse(raw) as unknown)
