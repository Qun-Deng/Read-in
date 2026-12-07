import { defineConfig, devices } from '@playwright/test'

const port = Number(process.env.E2E_PORT ?? 5173)
const baseURL = `http://127.0.0.1:${port}`
const reuseExistingServer = process.env.E2E_REUSE_SERVER === 'true'

export default defineConfig({
  testDir: './e2e',
  reporter: 'list',
  use: {
    baseURL,
    channel: 'msedge',
    screenshot: 'only-on-failure',
  },
  projects: [
    {
      name: 'desktop',
      use: { ...devices['Desktop Chrome'], channel: 'msedge' },
    },
    {
      name: 'mobile',
      use: { ...devices['Pixel 7'], channel: 'msedge' },
    },
  ],
  webServer: {
    command: `npm run dev -- --host 127.0.0.1 --port ${port}`,
    url: `${baseURL}/login`,
    reuseExistingServer,
    timeout: 60_000,
  },
})
