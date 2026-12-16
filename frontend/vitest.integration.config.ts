import { fileURLToPath, URL } from 'node:url'
import { z } from 'zod'
import type { TransferFixture } from './src/integration/transfer-fixture.ts'
import { defineConfig } from 'vitest/config'
const raw = process.env['SECUREPAY_TRANSFER_FIXTURE']
if (!raw)
  throw new Error('Run python3 scripts/auth-integration.py to provision an isolated backend')
const transferFixture: TransferFixture = z
  .object({
    senderToken: z.string().min(1),
    recipientToken: z.string().min(1),
    sourceId: z.string().uuid(),
    destinationId: z.string().uuid(),
  })
  .parse(JSON.parse(raw) as unknown)
export default defineConfig({
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  test: {
    environment: 'node',
    provide: { transferFixture },
    include: ['src/integration/**/*.integration.ts'],
    testTimeout: 20000,
  },
})
