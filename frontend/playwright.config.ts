import { defineConfig, devices } from '@playwright/test'

const channel = process.env.FRONTEND_TEST_BROWSER_CHANNEL

export default defineConfig({
  testDir: './e2e',
  globalSetup: './e2e/start-server.ts',
  use: { baseURL: 'http://127.0.0.1:4173', channel },
  projects: [
    {
      name: 'desktop',
      use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 900 } },
    },
    { name: 'mobile', use: { ...devices['Pixel 7'] } },
  ],
})
