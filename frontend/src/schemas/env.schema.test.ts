import { describe, expect, it } from 'vitest'
import { publicEnvSchema, proxyEnvSchema } from './env.schema'

describe('environment validation', () => {
  it('defaults to a same-origin API and local development proxy', () => {
    expect(publicEnvSchema.parse({}).VITE_API_BASE_URL).toBe('/api')
    expect(publicEnvSchema.parse({ VITE_API_BASE_URL: '/' }).VITE_API_BASE_URL).toBe('/')
    expect(proxyEnvSchema.parse({}).BACKEND_PROXY_TARGET).toBe('http://127.0.0.1:8080')
  })

  it('supports an explicit backend URL and normalizes trailing slashes', () => {
    expect(
      publicEnvSchema.parse({ VITE_API_BASE_URL: 'https://example.test/api/' }).VITE_API_BASE_URL,
    ).toBe('https://example.test/api')
  })

  it.each([
    '',
    '//example.test/api',
    'javascript:alert(1)',
    'ftp://example.test',
    'https://user:password@example.test/api',
    '/api?key=value',
  ])('rejects invalid API configuration: %s', (value) => {
    expect(publicEnvSchema.safeParse({ VITE_API_BASE_URL: value }).success).toBe(false)
  })
})
