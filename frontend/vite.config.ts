import { fileURLToPath, URL } from 'node:url'
import react from '@vitejs/plugin-react'
import { loadEnv } from 'vite'
import { defineConfig } from 'vitest/config'
import { publicEnvSchema, proxyEnvSchema } from './src/schemas/env.schema.ts'

export default defineConfig(({ mode }) => {
  const loaded = { ...loadEnv(mode, process.cwd(), ''), ...process.env }
  // Validate at dev/build startup as well as when the browser app initializes.
  publicEnvSchema.parse({ VITE_API_BASE_URL: loaded['VITE_API_BASE_URL'] })
  const proxy = proxyEnvSchema.parse({ BACKEND_PROXY_TARGET: loaded['BACKEND_PROXY_TARGET'] })

  return {
    plugins: [react()],
    cacheDir: process.env['SECUREPAY_VITE_CACHE_DIR'] ?? 'node_modules/.vite',
    resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
    server: {
      host: '127.0.0.1',
      port: 5173,
      strictPort: true,
      proxy: { '/api': { target: proxy.BACKEND_PROXY_TARGET, changeOrigin: true } },
    },
    build: { manifest: true },
    preview: { host: '127.0.0.1', port: 4173, strictPort: true },
    test: {
      include: ['src/**/*.test.{ts,tsx}'],
      environment: 'jsdom',
      setupFiles: ['./src/test/setup.ts'],
      clearMocks: true,
      restoreMocks: true,
    },
  }
})
