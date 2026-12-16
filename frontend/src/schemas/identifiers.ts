import { z } from 'zod'
export const accountIdSchema = z.string().uuid()
