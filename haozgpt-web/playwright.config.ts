import { defineConfig } from '@playwright/test'

const fullStack = process.env.HAOZGPT_E2E_FULLSTACK === 'true'

export default defineConfig({
  testDir: './tests/e2e',
  timeout: 60_000,
  outputDir: process.env.HAOZGPT_E2E_OUTPUT_DIR ?? './output/playwright/e2e-results',
  fullyParallel: false,
  retries: process.env.CI ? 1 : 0,
  workers: 1,
  reporter: process.env.CI ? 'github' : 'line',
  use: {
    baseURL: process.env.HAOZGPT_E2E_BASE_URL ?? 'http://127.0.0.1:4173',
    channel: process.env.PLAYWRIGHT_CHANNEL,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  webServer: fullStack ? undefined : {
    command: 'npm run dev -- --host 127.0.0.1 --port 4173',
    url: 'http://127.0.0.1:4173',
    reuseExistingServer: false,
  },
})
