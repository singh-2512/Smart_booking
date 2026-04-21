import { screen } from '@testing-library/react';
import axe from 'axe-core';
import { afterEach, beforeAll, vi } from 'vitest';
import type {
  AdminBookingRow,
  Availability,
  AuditRow,
  Booking,
  ResourceDetail,
  ResourceSummary,
  Session,
  User,
  WaitlistEntry,
} from '../api/types.ts';
import { customer, mockApi, renderApp, token } from './render.tsx';

/**
 * Automated accessibility checks (TEST-21) on every main page, rendered through the real router
 * with realistic data. Colour contrast is excluded because jsdom does no layout or painting; it
 * is covered by the design tokens (Part B2) and the Playwright + axe run in a real browser.
 */

const RESOURCE_ID = '00000000-0000-7000-8000-000000000004';
const BOOKING_ID = '22222222-2222-7222-8222-222222222222';
const admin: User = { ...customer, id: '33333333-3333-7333-8333-333333333333', role: 'ADMIN' };

const summary: ResourceSummary = {
  id: RESOURCE_ID,
  name: 'Thames Room',
  type: 'MEETING_ROOM',
  location: 'London · Shoreditch · Floor 1',
  capacity: 6,
  amenities: ['display', 'video-conferencing'],
  timezone: 'Europe/London',
  slotMinutes: 15,
  active: true,
  photoUrl: '/media/resources/00000000-0000-7000-8000-000000000004/photo.jpg',
};

const detail: ResourceDetail = {
  ...summary,
  description: 'Six-seat room overlooking the courtyard.',
  policy: {
    holdMinutes: 10,
    waitlistOfferMinutes: 15,
    slotMinutes: 15,
    minBookingMinutes: 30,
    maxBookingMinutes: 240,
    bookingHorizonDays: 60,
    cancellationCutoffMinutes: 120,
  },
  operatingHours: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY'].map((day) => ({
    day: day as ResourceDetail['operatingHours'][number]['day'],
    opens: '08:00',
    closes: '18:00',
  })),
  version: 1,
};

function availability(): Availability {
  const date = '2030-06-04';
  const slots = Array.from({ length: 8 }, (_, i) => {
    const start = new Date(Date.UTC(2030, 5, 4, 8, i * 15));
    const end = new Date(start.getTime() + 15 * 60_000);
    const statuses = ['AVAILABLE', 'AVAILABLE', 'HELD', 'BOOKED', 'BLACKOUT'] as const;
    return {
      start: start.toISOString(),
      end: end.toISOString(),
      status: statuses[i % statuses.length] ?? 'AVAILABLE',
    };
  });
  return {
    resourceId: RESOURCE_ID,
    timezone: 'Europe/London',
    slotMinutes: 15,
    generatedAt: '2030-06-03T12:00:00Z',
    days: [
      {
        date,
        openWindows: [{ start: '2030-06-04T07:00:00Z', end: '2030-06-04T17:00:00Z' }],
        slots,
      },
    ],
  };
}

const booking: Booking = {
  id: BOOKING_ID,
  resource: {
    id: RESOURCE_ID,
    name: 'Thames Room',
    type: 'MEETING_ROOM',
    location: summary.location,
    timezone: 'Europe/London',
  },
  startAt: '2030-06-04T09:00:00Z',
  endAt: '2030-06-04T10:00:00Z',
  status: 'CONFIRMED',
  holdExpiresAt: null,
  confirmedAt: '2030-06-03T12:01:00Z',
  cancelledAt: null,
  expiredAt: null,
  createdAt: '2030-06-03T12:00:00Z',
};

const entry: WaitlistEntry = {
  id: '44444444-4444-7444-8444-444444444444',
  resourceId: RESOURCE_ID,
  resourceName: 'Thames Room',
  timezone: 'Europe/London',
  startAt: '2030-06-04T11:00:00Z',
  endAt: '2030-06-04T12:00:00Z',
  status: 'WAITING',
  offeredBookingId: null,
  offerExpiresAt: null,
  createdAt: '2030-06-03T12:00:00Z',
};

const session: Session = {
  id: '55555555-5555-7555-8555-555555555555',
  startedAt: '2030-06-03T12:00:00Z',
  lastUsedAt: '2030-06-03T12:05:00Z',
  expiresAt: '2030-07-03T12:00:00Z',
  userAgent: 'Mozilla/5.0',
  current: true,
};

const adminRow: AdminBookingRow = {
  id: BOOKING_ID,
  resourceId: RESOURCE_ID,
  resourceName: 'Thames Room',
  resourceTimezone: 'Europe/London',
  userId: customer.id,
  userEmail: customer.email,
  userName: customer.displayName,
  startAt: booking.startAt,
  endAt: booking.endAt,
  status: 'CONFIRMED',
  createdAt: booking.createdAt,
};

const auditRow: AuditRow = {
  id: '66666666-6666-7666-8666-666666666666',
  occurredAt: '2030-06-03T12:01:00Z',
  actorId: customer.id,
  actorEmail: customer.email,
  action: 'BOOKING_CONFIRMED',
  entityType: 'booking',
  entityId: BOOKING_ID,
  correlationId: 'c0ffee00-0000-4000-8000-000000000000',
  metadata: {},
};

const page = <T,>(items: T[]) => ({
  items,
  page: 0,
  size: 20,
  totalItems: items.length,
  totalPages: 1,
});

/** Answers every request the pages make; `user` decides who the refresh cookie belongs to. */
function serve(user: User | null) {
  mockApi((url) => {
    const path = new URL(url, 'http://localhost').pathname.replace('/api/v1', '');
    if (path === '/auth/refresh') {
      return user ? { status: 200, body: token(user) } : { status: 401, body: {} };
    }
    if (path === '/users/me') return { status: 200, body: user };
    if (path === '/users/me/sessions') return { status: 200, body: [session] };
    if (path === '/resources') return { status: 200, body: page([summary]) };
    if (path === `/resources/${RESOURCE_ID}`) return { status: 200, body: detail };
    if (path === `/resources/${RESOURCE_ID}/availability`) {
      return { status: 200, body: availability() };
    }
    if (path === '/bookings/mine') return { status: 200, body: page([booking]) };
    if (path === `/bookings/${BOOKING_ID}`) return { status: 200, body: booking };
    if (path === '/waitlist/mine') return { status: 200, body: page([entry]) };
    if (path === '/admin/resources') return { status: 200, body: page([summary]) };
    if (path === `/admin/resources/${RESOURCE_ID}`) return { status: 200, body: detail };
    if (path === `/admin/resources/${RESOURCE_ID}/blackouts`) return { status: 200, body: [] };
    if (path === '/admin/bookings') return { status: 200, body: page([adminRow]) };
    if (path === '/admin/audit') return { status: 200, body: page([auditRow]) };
    return undefined;
  });
}

async function violations() {
  const results = await axe.run(document.body, {
    runOnly: {
      type: 'tag',
      values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa', 'best-practice'],
    },
    rules: { 'color-contrast': { enabled: false } },
  });
  return results.violations.map(
    (v) => `${v.id}: ${v.help} — ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`,
  );
}

beforeAll(() => {
  // axe probes icon fonts with a canvas, which jsdom does not implement; report "no canvas".
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
});

afterEach(() => {
  vi.unstubAllGlobals();
  document.body.innerHTML = '';
});

const pages: { name: string; path: string; user: User | null; heading: string | RegExp }[] = [
  { name: 'sign in', path: '/login', user: null, heading: 'Sign in' },
  { name: 'register', path: '/register', user: null, heading: 'Create an account' },
  { name: 'forgot password', path: '/forgot-password', user: null, heading: /reset/i },
  { name: 'catalogue', path: '/', user: customer, heading: 'Find a space' },
  {
    name: 'availability',
    path: `/resources/${RESOURCE_ID}`,
    user: customer,
    heading: 'Thames Room',
  },
  { name: 'my bookings', path: '/bookings', user: customer, heading: 'My bookings' },
  {
    name: 'booking details',
    path: `/bookings/${BOOKING_ID}`,
    user: customer,
    heading: /Thames Room|Booking/,
  },
  { name: 'waitlist', path: '/waitlist', user: customer, heading: 'Waitlist' },
  { name: 'account', path: '/account', user: customer, heading: 'Account' },
  { name: 'admin resources', path: '/admin/resources', user: admin, heading: 'Resources' },
  {
    name: 'admin resource form',
    path: `/admin/resources/${RESOURCE_ID}`,
    user: admin,
    heading: 'Thames Room',
  },
  { name: 'admin bookings', path: '/admin/bookings', user: admin, heading: 'Bookings' },
  { name: 'audit log', path: '/admin/audit', user: admin, heading: 'Audit log' },
];

describe('accessibility (axe)', () => {
  it('reports a known violation (the check itself works)', async () => {
    document.body.innerHTML = '<main><img src="room.jpg"><input type="text"></main>';

    const found = await violations();

    expect(found.some((v) => v.startsWith('image-alt'))).toBe(true);
    expect(found.some((v) => v.startsWith('label'))).toBe(true);
  });

  it.each(pages)('$name page has no violations', async ({ path, user, heading }) => {
    serve(user);
    renderApp(path);
    await screen.findByRole('heading', { level: 1, name: heading });
    // Let follow-up queries (lists, sessions, blackouts) settle before scanning.
    await new Promise((resolve) => setTimeout(resolve, 50));

    expect(await violations()).toEqual([]);
  });
});
