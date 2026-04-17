import AxeBuilder from '@axe-core/playwright';
import { expect, test, type Page } from '@playwright/test';
import { ADMIN, HARBOUR, signIn } from './support.ts';

/**
 * Accessibility in a real browser (TEST-21), including colour contrast, which the jsdom suite in the
 * frontend cannot check. Runs at desktop and phone size (projects in playwright.config.ts).
 */
const TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

async function expectNoViolations(page: Page) {
  const results = await new AxeBuilder({ page }).withTags(TAGS).analyze();
  const summary = results.violations.map(
    (v) => `${v.id} (${v.impact}): ${v.help} — ${v.nodes.slice(0, 3).map((n) => n.target.join(' ')).join(', ')}`,
  );
  expect(summary).toEqual([]);
}

test('public pages', async ({ page }) => {
  for (const path of ['/login', '/register', '/forgot-password']) {
    await page.goto(path);
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    await expectNoViolations(page);
  }
});

test('signed-in pages', async ({ page }) => {
  await signIn(page, ADMIN.email, ADMIN.password);
  for (const path of ['/', `/resources/${HARBOUR.id}`, '/bookings', '/waitlist', '/account', '/admin/resources',
    `/admin/resources/${HARBOUR.id}`, '/admin/bookings', '/admin/audit']) {
    await page.goto(path);
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    await page.waitForLoadState('networkidle');
    await expectNoViolations(page);
  }
});
