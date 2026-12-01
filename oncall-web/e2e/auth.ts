import type { Page } from '@playwright/test'
export async function mockSession(page: Page): Promise<void> {
  await page.route('**/api/v1/auth/login', (route) =>
    route.fulfill({
      json: { data: { accessToken: 'browser-test-session', expiresAt: '2099-01-01T00:00:00Z' } },
    }),
  )
  await page.route('**/api/v1/auth/logout', (route) =>
    route.fulfill({ json: { data: { revoked: true } } }),
  )
}
