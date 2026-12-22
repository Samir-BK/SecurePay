import { fileURLToPath, URL } from 'node:url'
import { z } from 'zod'
import type { FundingFixture } from './src/integration/funding-fixture.ts'
import type { TransferFixture } from './src/integration/transfer-fixture.ts'
import { defineConfig } from 'vitest/config'
const raw = process.env['SECUREPAY_TRANSFER_FIXTURE']
if (!raw)
  throw new Error('Run python3 scripts/auth-integration.py to provision an isolated backend')
const transferFixture: TransferFixture = z
  .object({
    senderToken: z.string().min(1),
    recipientToken: z.string().min(1),
    pendingId: z.string().uuid(),
    sourceId: z.string().uuid(),
    destinationId: z.string().uuid(),
  })
  .parse(JSON.parse(raw) as unknown)
const rawFunding = process.env['SECUREPAY_FUNDING_FIXTURE']
if (!rawFunding)
  throw new Error('Run python3 scripts/auth-integration.py to provision isolated funding fixtures')
const fundingFixture: FundingFixture = z
  .object({
    adminToken: z.string().min(1),
    customerToken: z.string().min(1),
    destinationId: z.string().uuid(),
    frozenId: z.string().uuid(),
    pendingId: z.string().uuid(),
    pendingKey: z.string().uuid(),
  })
  .parse(JSON.parse(rawFunding) as unknown)
export default defineConfig({
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  test: {
    environment: 'node',
    setupFiles: ['./src/integration/cookie-transport.ts'],
    provide: { transferFixture, fundingFixture },
    include: ['src/integration/**/*.integration.ts'],
    testTimeout: 20000,
  },
})
