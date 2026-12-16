import { defineConfig } from '@playwright/test'
import { fixture } from './e2e/environment.ts'
export default defineConfig({
  testDir: './e2e',
  fullyParallel: false,
  workers: 2,
  forbidOnly: true,
  retries: 0,
  timeout: 60000,
  globalTimeout: 900000,
  expect: { timeout: 10000 },
  reporter: [['list']],
  preserveOutput: 'never',
  use: { baseURL: fixture.baseURL, headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  projects: [
    {
      name: 'chromium-native-checks',
      testMatch: /native-zoom|server-expiry/,
      use: { browserName: 'chromium' },
    },
    {
      name: 'chromium-desktop',
      testIgnore: /native-zoom|server-expiry/,
      use: { browserName: 'chromium', viewport: { width: 1440, height: 900 } },
    },
    {
      name: 'firefox-desktop',
      testIgnore: /native-zoom|server-expiry/,
      use: { browserName: 'firefox', viewport: { width: 1440, height: 900 } },
    },
    {
      name: 'webkit-desktop',
      testIgnore: /native-zoom|server-expiry/,
      use: { browserName: 'webkit', viewport: { width: 1440, height: 900 } },
    },
    {
      name: 'chromium-touch-phone',
      testIgnore: /native-zoom|server-expiry/,
      use: {
        browserName: 'chromium',
        viewport: { width: 320, height: 800 },
        isMobile: true,
        hasTouch: true,
      },
    },
    {
      name: 'webkit-touch-tablet',
      testIgnore: /native-zoom|server-expiry/,
      use: {
        browserName: 'webkit',
        viewport: { width: 768, height: 1024 },
        isMobile: true,
        hasTouch: true,
      },
    },
  ],
})
