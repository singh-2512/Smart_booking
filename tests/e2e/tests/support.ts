import { expect, request, type APIRequestContext, type Page } from '@playwright/test';

/** Node-side access (not the browser): the API through the edge, and Mailpit's HTTP API. */
export const API = process.env.API_URL ?? 'http://localhost:3000';
export const MAILPIT = process.env.MAILPIT_URL ?? 'http://localhost:8025';
export const PASSWORD = 'correct horse e2e battery';
export const ADMIN = {
  email: process.env.ADMIN_EMAIL ?? 'admin@smart-booking.test',
  password: process.env.ADMIN_PASSWORD ?? 'orange lantern harbour 2026',
};
/** Harbour Room (seed): Asia/Kolkata, weekdays 08:00–20:00, 15-minute grid, no cancellation cut-off. */
export const HARBOUR = { id: '00000000-0000-7000-8000-000000000001', name: 'Harbour Room', zone: 'Asia/Kolkata' };

export function uniqueEmail(tag: string): string {
  return `e2e-${tag}-${Date.now()}-${Math.floor(Math.random() * 1e6)}@example.test`;
}

/** A random future weekday (7–45 days ahead) and a start hour 09–17, as Kolkata local values. */
export function randomSlot(): { date: string; hour: number } {
  for (;;) {
    const days = 7 + Math.floor(Math.random() * 38);
    const d = new Date(Date.now() + days * 86_400_000);
    const local = new Date(d.toLocaleString('en-US', { timeZone: HARBOUR.zone }));
    const weekday = local.getDay();
    if (weekday >= 1 && weekday <= 5) {
      const date = `${local.getFullYear()}-${String(local.getMonth() + 1).padStart(2, '0')}-${String(local.getDate()).padStart(2, '0')}`;
      return { date, hour: 9 + Math.floor(Math.random() * 9) };
    }
  }
}

/** The same local time as an ISO instant (Kolkata is UTC+05:30, no DST). */
export function kolkataInstant(date: string, hour: number, minute = 0): string {
  const utc = new Date(`${date}T${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')}:00+05:30`);
  return utc.toISOString();
}

/** Waits for the newest email to `address` and returns the first link matching `pattern`. */
export async function linkFromEmail(address: string, pattern: RegExp): Promise<string> {
  const mailpit = await request.newContext({ baseURL: MAILPIT });
  try {
    for (let attempt = 0; attempt < 40; attempt++) {
      const search = await mailpit.get(`/api/v1/search?query=${encodeURIComponent(`to:"${address}"`)}`);
      const { messages } = (await search.json()) as { messages: { ID: string }[] };
      if (messages.length > 0) {
        const message = await (await mailpit.get(`/api/v1/message/${messages[0]!.ID}`)).json();
        const match = (message.Text as string).match(pattern);
        if (match) return match[0];
      }
      await new Promise((resolve) => setTimeout(resolve, 500));
    }
    throw new Error(`No email with ${pattern} for ${address}`);
  } finally {
    await mailpit.dispose();
  }
}

export async function signInViaApi(api: APIRequestContext, email: string, password: string): Promise<string> {
  const login = await api.post('/api/v1/auth/login', { data: { email, password } });
  expect(login.status()).toBe(200);
  return ((await login.json()) as { accessToken: string }).accessToken;
}

export async function signIn(page: Page, email: string, password: string): Promise<void> {
  await page.goto('/login');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();
}

/** Opens a resource's availability for a date and selects [hh:00, hh:30). */
export async function selectHalfHour(page: Page, resourceId: string, date: string, hour: number): Promise<void> {
  await page.goto(`/resources/${resourceId}`);
  await page.getByLabel('Date').fill(date);
  const hh = String(hour).padStart(2, '0');
  await page.getByRole('button', { name: new RegExp(`^${hh}:00 to ${hh}:15`) }).click();
  await page.getByRole('button', { name: new RegExp(`^${hh}:15 to ${hh}:30`) }).click();
}
