// Response and request shapes of the backend API (/api/v1). Kept in one place so a contract
// change shows up as a type error everywhere it matters. Source of truth:
// GET /api/v1/docs/openapi.json.

export type Role = 'CUSTOMER' | 'ADMIN';

export interface User {
  id: string;
  email: string;
  displayName: string;
  role: Role;
  emailVerified: boolean;
}

export interface TokenResponse {
  accessToken: string;
  tokenType: 'Bearer';
  expiresIn: number;
  user: User;
}

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  totalItems: number;
  totalPages: number;
}

export type ResourceType = 'MEETING_ROOM' | 'COWORKING_SPACE' | 'SPORTS_FACILITY';

export interface Policy {
  holdMinutes: number;
  waitlistOfferMinutes: number;
  slotMinutes: number;
  minBookingMinutes: number;
  maxBookingMinutes: number;
  bookingHorizonDays: number;
  cancellationCutoffMinutes: number;
}

export type DayOfWeek =
  'MONDAY' | 'TUESDAY' | 'WEDNESDAY' | 'THURSDAY' | 'FRIDAY' | 'SATURDAY' | 'SUNDAY';

export interface Hours {
  day: DayOfWeek;
  opens: string;
  closes: string;
}

export interface ResourceSummary {
  id: string;
  name: string;
  type: ResourceType;
  location: string;
  capacity: number;
  amenities: string[];
  timezone: string;
  slotMinutes: number;
  active: boolean;
  /** Same-origin path under /media/, or null when the resource has no photograph (RES-12). */
  photoUrl: string | null;
}

export interface ResourceDetail {
  id: string;
  name: string;
  description: string;
  type: ResourceType;
  location: string;
  capacity: number;
  amenities: string[];
  timezone: string;
  active: boolean;
  policy: Policy;
  operatingHours: Hours[];
  version: number;
  photoUrl: string | null;
}

export interface ResourceRequest {
  name: string;
  description: string;
  type: ResourceType;
  location: string;
  capacity: number;
  amenities: string[];
  timezone: string;
  policy: Policy;
  operatingHours: Hours[];
  version?: number;
}

export type SlotStatus = 'AVAILABLE' | 'HELD' | 'BOOKED' | 'BLACKOUT' | 'UNAVAILABLE';

export interface Slot {
  start: string;
  end: string;
  status: SlotStatus;
}

export interface AvailabilityDay {
  date: string;
  openWindows: { start: string; end: string }[];
  slots: Slot[];
}

export interface Availability {
  resourceId: string;
  timezone: string;
  slotMinutes: number;
  generatedAt: string;
  days: AvailabilityDay[];
}

export type BookingStatus = 'HELD' | 'CONFIRMED' | 'CANCELLED' | 'EXPIRED';

export interface BookingResource {
  id: string;
  name: string;
  type: ResourceType;
  location: string;
  timezone: string;
}

export interface Booking {
  id: string;
  resource: BookingResource;
  startAt: string;
  endAt: string;
  status: BookingStatus;
  holdExpiresAt: string | null;
  confirmedAt: string | null;
  cancelledAt: string | null;
  expiredAt: string | null;
  createdAt: string;
}

export type WaitlistStatus =
  'WAITING' | 'OFFERED' | 'ACCEPTED' | 'DECLINED' | 'EXPIRED' | 'CANCELLED';

export interface WaitlistEntry {
  id: string;
  resourceId: string;
  resourceName: string;
  timezone: string;
  startAt: string;
  endAt: string;
  status: WaitlistStatus;
  offeredBookingId: string | null;
  offerExpiresAt: string | null;
  createdAt: string;
}

export interface Session {
  id: string;
  startedAt: string;
  lastUsedAt: string;
  expiresAt: string;
  userAgent: string | null;
  current: boolean;
}

export interface Blackout {
  id: string;
  resourceId: string;
  startsAt: string;
  endsAt: string;
  reason: string;
}

export interface AdminBookingRow {
  id: string;
  resourceId: string;
  resourceName: string;
  resourceTimezone: string;
  userId: string;
  userEmail: string;
  userName: string;
  startAt: string;
  endAt: string;
  status: BookingStatus;
  createdAt: string;
}

export interface AuditRow {
  id: string;
  occurredAt: string;
  actorId: string | null;
  actorEmail: string | null;
  action: string;
  entityType: string;
  entityId: string | null;
  correlationId: string | null;
  metadata: Record<string, unknown>;
}
