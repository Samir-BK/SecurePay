import { defineConfig } from '@playwright/test'
import { fixture } from './e2e-async/environment.ts'
export default defineConfig({
  testDir: './e2e-async',
  workers: 1,
  fullyParallel: false,
  retries: 0,
  forbidOnly: true,
  timeout: 90000,
  expect: { timeout: 20000 },
  reporter: [['list']],
  preserveOutput: 'never',
  use: { baseURL: fixture.baseURL, headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  projects: [
    {
      name: 'async-chromium',
      use: { browserName: 'chromium', viewport: { width: 1440, height: 900 } },
    },
    {
      name: 'async-firefox',
      use: { browserName: 'firefox', viewport: { width: 1440, height: 900 } },
    },
    {
      name: 'async-webkit',
      use: { browserName: 'webkit', viewport: { width: 1440, height: 900 } },
    },
    {
      name: 'async-touch-phone',
      use: {
        browserName: 'chromium',
        viewport: { width: 320, height: 800 },
        isMobile: true,
        hasTouch: true,
      },
    },
    {
      name: 'async-touch-tablet',
      use: {
        browserName: 'webkit',
        viewport: { width: 768, height: 1024 },
        isMobile: true,
        hasTouch: true,
      },
    },
  ],
})
