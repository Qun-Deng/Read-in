import { defineConfig, devices } from '@playwright/test'

const port = Number(process.env.E2E_PORT ?? 5173)
const baseURL = `http://127.0.0.1:${port}`
const reuseExistingServer = process.env.E2E_REUSE_SERVER === 'true'
// Edge stays the default on Windows dev machines; elsewhere (Linux CI, macOS)
// use Playwright's bundled Chromium unless PW_CHANNEL names a browser channel.
const channel = process.env.PW_CHANNEL || (process.platform === 'win32' ? 'msedge' : undefined)

export default defineConfig({
  testDir: './e2e',
  reporter: 'list',
  use: {
    baseURL,
    channel,
    screenshot: 'only-on-failure',
  },
  projects: [
    {
      name: 'desktop',
      use: { ...devices['Desktop Chrome'], channel },
    },
    {
      name: 'mobile',
      use: { ...devices['Pixel 7'], channel },
    },
  ],
  webServer: {
    command: `npm run dev -- --host 127.0.0.1 --port ${port}`,
    url: `${baseURL}/login`,
    reuseExistingServer,
    timeout: 60_000,
  },
})
