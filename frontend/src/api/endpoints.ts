import { api, newIdempotencyKey } from './client.ts';
import type {
  AdminBookingRow,
  AuditRow,
  Availability,
  Blackout,
  Booking,
  Page,
  ResourceDetail,
  ResourceRequest,
  ResourceSummary,
  ResourceType,
  Session,
  TokenResponse,
  User,
  WaitlistEntry,
} from './types.ts';

function query(params: Record<string, string | number | string[] | undefined | null>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null || value === '') continue;
    if (Array.isArray(value)) {
      value.forEach((v) => {
        search.append(key, v);
      });
    } else {
      search.append(key, String(value));
    }
  }
  const text = search.toString();
  return text ? `?${text}` : '';
}

// ---------------------------------------------------------------- auth & account
export const auth = {
  register: (body: { email: string; password: string; displayName: string }) =>
    api<{ message: string }>('/auth/register', { method: 'POST', body, noRetry: true }),
  login: (body: { email: string; password: string }) =>
    api<TokenResponse>('/auth/login', { method: 'POST', body, noRetry: true }),
  logout: () =>
    api<undefined>('/auth/logout', {
      method: 'POST',
      noRetry: true,
      headers: { 'X-Requested-With': 'smart-booking' },
    }),
  verifyEmail: (token: string) =>
    api<User>('/auth/verify-email', { method: 'POST', body: { token }, noRetry: true }),
  resendVerification: () => api<undefined>('/auth/resend-verification', { method: 'POST' }),
  forgotPassword: (email: string) =>
    api<undefined>('/auth/forgot-password', { method: 'POST', body: { email }, noRetry: true }),
  resetPassword: (token: string, newPassword: string) =>
    api<undefined>('/auth/reset-password', {
      method: 'POST',
      body: { token, newPassword },
      noRetry: true,
    }),
};

export const account = {
  me: () => api<User>('/users/me'),
  rename: (displayName: string) =>
    api<User>('/users/me', { method: 'PATCH', body: { displayName } }),
  changePassword: (currentPassword: string, newPassword: string) =>
    api<undefined>('/users/me/password', {
      method: 'POST',
      body: { currentPassword, newPassword },
    }),
  sessions: () => api<Session[]>('/users/me/sessions'),
  revokeSession: (id: string) => api<undefined>(`/users/me/sessions/${id}`, { method: 'DELETE' }),
  revokeAllSessions: () => api<undefined>('/users/me/sessions', { method: 'DELETE' }),
};

// ---------------------------------------------------------------- catalogue
export interface ResourceSearch {
  q?: string;
  type?: ResourceType | '';
  minCapacity?: number | undefined;
  amenity?: string[];
  location?: string;
  page?: number;
  size?: number;
  sort?: string;
}

export const resources = {
  search: (s: ResourceSearch) =>
    api<Page<ResourceSummary>>(
      `/resources${query({ q: s.q, type: s.type, minCapacity: s.minCapacity, amenity: s.amenity, location: s.location, page: s.page, size: s.size, sort: s.sort })}`,
    ),
  get: (id: string) => api<ResourceDetail>(`/resources/${id}`),
  availability: (id: string, date: string, days = 1) =>
    api<Availability>(`/resources/${id}/availability${query({ date, days })}`),
};

// ---------------------------------------------------------------- bookings & waitlist
export const bookings = {
  /** The key must be reused when the same hold attempt is retried. */
  hold: (
    body: { resourceId: string; startAt: string; endAt: string },
    idempotencyKey = newIdempotencyKey(),
  ) =>
    api<Booking>('/bookings/holds', {
      method: 'POST',
      body,
      headers: { 'Idempotency-Key': idempotencyKey },
    }),
  confirm: (id: string) => api<Booking>(`/bookings/${id}/confirm`, { method: 'POST' }),
  cancel: (id: string) => api<Booking>(`/bookings/${id}/cancel`, { method: 'POST' }),
  get: (id: string) => api<Booking>(`/bookings/${id}`),
  mine: (when: 'upcoming' | 'past', page = 0) =>
    api<Page<Booking>>(`/bookings/mine${query({ when, page, size: 20 })}`),
};

export const waitlist = {
  join: (body: { resourceId: string; startAt: string; endAt: string }) =>
    api<WaitlistEntry>('/waitlist', { method: 'POST', body }),
  mine: (page = 0) => api<Page<WaitlistEntry>>(`/waitlist/mine${query({ page, size: 20 })}`),
  leave: (id: string) => api<WaitlistEntry>(`/waitlist/${id}`, { method: 'DELETE' }),
  accept: (id: string) => api<Booking>(`/waitlist/${id}/accept`, { method: 'POST' }),
  decline: (id: string) => api<WaitlistEntry>(`/waitlist/${id}/decline`, { method: 'POST' }),
};

// ---------------------------------------------------------------- administration
export const admin = {
  uploadPhoto: (id: string, file: File) =>
    api<ResourceDetail>(`/admin/resources/${id}/photo`, { method: 'PUT', file }),
  removePhoto: (id: string) =>
    api<ResourceDetail>(`/admin/resources/${id}/photo`, { method: 'DELETE' }),
  resources: (q: string, page = 0) =>
    api<Page<ResourceSummary>>(`/admin/resources${query({ q, page, size: 20 })}`),
  resource: (id: string) => api<ResourceDetail>(`/admin/resources/${id}`),
  createResource: (body: ResourceRequest) =>
    api<ResourceDetail>('/admin/resources', { method: 'POST', body }),
  updateResource: (id: string, body: ResourceRequest) =>
    api<ResourceDetail>(`/admin/resources/${id}`, { method: 'PUT', body }),
  setActive: (id: string, active: boolean) =>
    api<ResourceDetail>(`/admin/resources/${id}/${active ? 'enable' : 'disable'}`, {
      method: 'POST',
    }),
  blackouts: (id: string, from: string, to: string) =>
    api<Blackout[]>(`/admin/resources/${id}/blackouts${query({ from, to })}`),
  addBlackout: (id: string, body: { startsAt: string; endsAt: string; reason: string }) =>
    api<Blackout>(`/admin/resources/${id}/blackouts`, { method: 'POST', body }),
  deleteBlackout: (id: string, blackoutId: string) =>
    api<undefined>(`/admin/resources/${id}/blackouts/${blackoutId}`, { method: 'DELETE' }),
  bookings: (f: { resourceId?: string; status?: string; page?: number }) =>
    api<Page<AdminBookingRow>>(
      `/admin/bookings${query({ resourceId: f.resourceId, status: f.status, page: f.page, size: 25 })}`,
    ),
  cancelBooking: (id: string) => api<Booking>(`/admin/bookings/${id}/cancel`, { method: 'POST' }),
  audit: (f: { entityType?: string; action?: string; page?: number }) =>
    api<Page<AuditRow>>(
      `/admin/audit${query({ entityType: f.entityType, action: f.action, page: f.page, size: 25 })}`,
    ),
};
