import { expect, request, test } from '@playwright/test';
import {
  ADMIN,
  API,
  HARBOUR,
  PASSWORD,
  kolkataInstant,
  linkFromEmail,
  randomSlot,
  selectHalfHour,
  signIn,
  signInViaApi,
  testPng,
  uniqueEmail,
} from './support.ts';

/**
 * The main user journeys in a real browser against the running stack (TEST-20, TEST-30): the
 * React app, nginx, API, PostgreSQL, Redis, outbox relay, SQS (ElasticMQ), notification worker and
 * Mailpit all take part.
 */
test.describe.serial('journeys', () => {
  // One registration per run: registration is limited to 10 per hour per client address, and the
  // limiter applies to these tests like to anyone. Later tests reuse this user.
  const customer = { email: uniqueEmail('journey') };

  test('register, verify by email, book, survive a reload, cancel', async ({ page }) => {
    const { email } = customer;
    await page.goto('/register');
    await page.getByLabel('Name').fill('E2E Journey');
    await page.getByLabel('Email').fill(email);
    await page.getByLabel('Password').fill(PASSWORD);
    await page.getByRole('button', { name: 'Create account' }).click();
    await expect(page.getByRole('heading', { name: 'Check your inbox' })).toBeVisible();

    // The verification email travels outbox → SQS → worker → SMTP (Mailpit).
    const link = await linkFromEmail(email, /http\S+\/verify-email\?token=\S+/);
    await page.goto(link);
    await expect(page.getByText('Your email address is verified')).toBeVisible();

    await signIn(page, email, PASSWORD);
    const { date, hour } = randomSlot();
    await selectHalfHour(page, HARBOUR.id, date, hour);
    await expect(page.getByText('Asia/Kolkata').first()).toBeVisible(); // times in the resource's zone
    await page.getByRole('button', { name: /^Hold this time for/ }).click();

    await expect(page).toHaveURL(/\/bookings\/[0-9a-f-]{36}$/);
    await expect(page.getByText('Held', { exact: true }).first()).toBeVisible();
    await page.getByRole('button', { name: 'Confirm booking' }).click();
    await expect(page.getByText('Confirmed', { exact: true }).first()).toBeVisible();

    // The session survives a full reload through the HttpOnly refresh cookie (AUTH-11).
    await page.reload();
    await expect(page.getByText('Confirmed', { exact: true }).first()).toBeVisible();

    await page.getByRole('link', { name: 'My bookings', exact: true }).click();
    await expect(page.getByRole('region', { name: 'My bookings table' }).getByText(HARBOUR.name)).toBeVisible();
    await page.getByRole('region', { name: 'My bookings table' }).getByRole('link').first().click();
    await page.getByRole('button', { name: /^Cancel/ }).first().click();
    await page.getByRole('dialog').getByRole('button', { name: 'Cancel booking' }).click();
    await expect(page.getByText('Cancelled', { exact: true }).first()).toBeVisible();

    // The confirmation email arrived as well.
    expect(await linkFromEmail(email, /http\S+\/bookings\/[0-9a-f-]{36}/)).toContain('/bookings/');
  });

  test('a freed slot is offered to the waiter, who accepts it', async ({ page }) => {
    // The bootstrap administrator books the slot through the API; the customer waits for it.
    const owner = await request.newContext({ baseURL: API });
    const ownerToken = await signInViaApi(owner, ADMIN.email, ADMIN.password);
    const { date, hour } = randomSlot();
    const startAt = kolkataInstant(date, hour);
    const endAt = kolkataInstant(date, hour, 30);
    const held = await owner.post('/api/v1/bookings/holds', {
      headers: { Authorization: `Bearer ${ownerToken}`, 'Idempotency-Key': crypto.randomUUID() },
      data: { resourceId: HARBOUR.id, startAt, endAt },
    });
    expect(held.status()).toBe(201);
    const bookingId = ((await held.json()) as { id: string }).id;
    const auth = { headers: { Authorization: `Bearer ${ownerToken}` } };
    expect((await owner.post(`/api/v1/bookings/${bookingId}/confirm`, auth)).status()).toBe(200);

    await signIn(page, customer.email, PASSWORD);

    await selectHalfHour(page, HARBOUR.id, date, hour);
    await page.getByRole('button', { name: 'Join the waitlist for this time' }).click();
    await expect(page).toHaveURL(/\/waitlist$/);
    await expect(page.getByText('Waiting', { exact: true }).first()).toBeVisible();

    // The owner cancels: the same transaction offers the slot to the waiter (D-04).
    expect((await owner.post(`/api/v1/bookings/${bookingId}/cancel`, auth)).status()).toBe(200);
    // WAIT-06: the waiter is told by email (outbox → SQS → worker → Mailpit), with the deadline.
    const offerLink = await linkFromEmail(customer.email, /https?:\/\/\S+\/waitlist\b/);
    await page.goto(new URL(offerLink).pathname);
    await page.getByRole('button', { name: 'Accept and book' }).click();
    await expect(page).toHaveURL(/\/bookings\/[0-9a-f-]{36}$/);
    await expect(page.getByText('Confirmed', { exact: true }).first()).toBeVisible();

    // Leave the slot free for later runs.
    await page.getByRole('button', { name: /^Cancel/ }).first().click();
    await page.getByRole('dialog').getByRole('button', { name: 'Cancel booking' }).click();
    await expect(page.getByText('Cancelled', { exact: true }).first()).toBeVisible();
    await owner.dispose();
  });

  test('an administrator creates a resource, customers find it, the audit log shows it', async ({ page }) => {
    const name = `E2E Room ${Date.now()}`;
    await signIn(page, ADMIN.email, ADMIN.password);
    await page.getByRole('link', { name: 'Admin', exact: true }).click();
    await page.getByRole('link', { name: 'New resource' }).click();
    await page.getByLabel('Name').fill(name);
    await page.getByLabel('Location').fill('E2E floor');
    await page.getByLabel('Time zone').fill('Europe/London');
    await page.getByLabel('Description').fill('Created by the end-to-end tests.');
    await page.getByRole('button', { name: 'Create resource' }).click();
    await expect(page.getByRole('heading', { name })).toBeVisible();

    // A photograph (RES-12): stored in S3Mock, served through the edge's /media/ under the CSP.
    await page.getByLabel('Photo file').setInputFiles({ name: 'room.png', mimeType: 'image/png', buffer: testPng() });
    await page.getByRole('button', { name: 'Upload photo' }).click();
    await expect(page.getByText('Photo updated.')).toBeVisible();

    await page.goto(`/?q=${encodeURIComponent(name)}`);
    await expect(page.getByRole('link', { name, exact: true })).toBeVisible();
    const thumb = page.locator('.resource-thumb').first();
    await expect(thumb).toHaveAttribute('src', /^\/media\/resources\/.+\.png$/);
    await expect.poll(() => thumb.evaluate((img: HTMLImageElement) => img.naturalWidth)).toBe(4);

    await page.goto('/admin/audit');
    await expect(page.getByText('RESOURCE_CREATED').first()).toBeVisible();

    // Disable it again so the catalogue stays clean.
    await page.goto('/admin/resources');
    await page.getByLabel('Search').fill(name);
    await page.getByRole('link', { name, exact: true }).click();
    await page.getByRole('button', { name: 'Disable' }).click();
    await expect(page.getByRole('button', { name: 'Enable' })).toBeVisible();
  });
});
