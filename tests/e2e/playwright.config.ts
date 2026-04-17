import { defineConfig, devices } from '@playwright/test';

/**
 * The browser always sees the app at http://localhost:3000 — the APP_PUBLIC_ORIGIN the API checks
 * on cookie endpoints and puts into email links. Inside the Playwright container that name is
 * mapped onto the Compose edge (EDGE_HOST, e.g. frontend:8080) with Chromium's host resolver rules,
 * so origin checks and links behave exactly as for a user.
 */
const edge = process.env.EDGE_HOST;

export default defineConfig({
  testDir: './tests',
  timeout: 60_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  workers: 1, // journeys share users and run in order
  retries: 0,
  reporter: [['list'], ['html', { open: 'never', outputFolder: 'playwright-report' }]],
  use: {
    baseURL: 'http://localhost:3000',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    timezoneId: 'Europe/Berlin', // differs from the resource zone, so viewer equivalents show up
    launchOptions: edge ? { args: [`--host-resolver-rules=MAP localhost:3000 ${edge}`] } : {},
  },
  projects: [
    { name: 'desktop', use: { ...devices['Desktop Chrome'] } },
    { name: 'mobile', use: { ...devices['Pixel 7'] }, testMatch: /a11y\.spec\.ts/ },
  ],
});
